package com.example.labelscan

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.Surface
import android.view.ViewGroup
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlayImage: ImageView
    private lateinit var resultText: TextView
    private lateinit var statusText: TextView

    private lateinit var engine: OcrEngine
    private lateinit var store: RecordStore
    private var template: Template = RoiTemplate.DEFAULT

    private var imageCapture: ImageCapture? = null
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val workExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var busy = false

    private val requestCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else status("需要相机权限才能拍照；仍可从相册导入图片")
    }
    private val pickImages = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        uris.forEach { process({ decodeUriSampled(it) }, "相册图片") }
    }
    private val createXlsx = registerForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) { uri ->
        if (uri != null) exportXlsx(uri)
    }
    private val calibrate = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        template = RoiTemplate.load(this)
        status("区域模板已更新：${template.fields.joinToString { it.label }}")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = RecordStore(this)
        template = RoiTemplate.load(this)
        engine = OcrEngine(this)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#F5F6F8")) }
        previewView = PreviewView(this).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
        root.addView(previewView)

        overlayImage = ImageView(this).apply { setBackgroundColor(Color.parseColor("#1A1A1A")); scaleType = ImageView.ScaleType.FIT_CENTER; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)) }
        root.addView(overlayImage)

        resultText = TextView(this).apply {
            textSize = 17f; setTextColor(Color.parseColor("#111111")); setPadding(dp(14), dp(10), dp(14), dp(6))
            text = "型号：—\n产品编号：—"
        }
        root.addView(resultText)

        statusText = TextView(this).apply {
            textSize = 12f; setTextColor(Color.parseColor("#5A6472")); setPadding(dp(14), 0, dp(14), dp(10))
            text = "初始化中…"
        }
        root.addView(statusText)

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(4), dp(8), dp(10)) }
        fun addButton(label: String, action: () -> Unit) {
            bar.addView(Button(this).apply {
                text = label; isAllCaps = false; textSize = 13f
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setOnClickListener { action() }
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(4), 0, dp(4), 0) }
            })
        }
        addButton("拍照识别") { takePhoto() }
        addButton("相册批量") { pickImages.launch("image/*") }
        addButton("校准区域") { calibrate.launch(Intent(this, CalibrationActivity::class.java)) }
        addButton("导出 Excel") { createXlsx.launch("铭牌记录.xlsx") }
        addButton("分享 CSV") { runCatching { startActivity(Intent.createChooser(store.shareCsvIntent(), "分享 CSV")) }.onFailure { toast("分享失败：${it.message}") } }
        addButton("查看表格") { showTable() }
        addButton("撤销") { store.deleteLast(); status("已撤销，当前 ${store.size()} 行"); resultText.text = lastRowText() }
        addButton("清空") {
            AlertDialog.Builder(this)
                .setTitle("清空记录").setMessage("将删除全部 ${store.size()} 行记录，不可恢复。")
                .setPositiveButton("清空") { _, _ -> store.clear(); status("记录已清空"); resultText.text = "型号：—\n产品编号：—" }
                .setNegativeButton("取消", null).show()
        }
        val scroller = HorizontalScrollView(this).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
        scroller.addView(bar); root.addView(scroller)
        setContentView(root)

        workExecutor.execute {
            engine.init()
            mainHandler.post {
                status("就绪 · ${engine.engineName} · 已有 ${store.size()} 行")
                val last = store.all().lastOrNull()
                if (last != null) resultText.text = "型号：${last.model}\n产品编号：${last.serial}"
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            startCamera() else requestCamera.launch(Manifest.permission.CAMERA)
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                imageCapture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setTargetRotation(previewView.display?.rotation ?: Surface.ROTATION_0).build()
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
            } catch (t: Throwable) { status("相机启动失败：${t.message}") }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhoto() {
        if (busy) { toast("正在处理上一张，请稍候"); return }
        val cap = imageCapture ?: run { toast("相机未就绪"); return }
        val dir = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "captures").apply { mkdirs() }
        val file = File(dir, "IMG_${System.currentTimeMillis()}.jpg")
        cap.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), cameraExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) { process({ decodeFileSampled(file) }, file.name) }
            override fun onError(e: ImageCaptureException) { mainHandler.post { status("拍照失败：${e.message}") } }
        })
    }

    private fun process(loader: () -> Bitmap?, tag: String) {
        busy = true; mainHandler.post { status("识别中：$tag") }
        workExecutor.execute {
            try {
                val src = loader() ?: throw IllegalStateException("图片解码失败")
                val quad = PlateLocator.locate(src)
                val plate = if (quad != null) PlateLocator.warp(src, quad)
                    else Bitmap.createScaledBitmap(src, PlateLocator.PLATE_W, PlateLocator.PLATE_H, true)
                val plateFile = File(cacheDir, "last_plate.png")
                FileOutputStream(plateFile).use { plate.compress(Bitmap.CompressFormat.PNG, 100, it) }
                RoiTemplate.setLastPlatePath(this, plateFile.absolutePath)

                val overlay = PlateLocator.overlay(plate, template)
                val values = template.fields.map { f -> engine.recognize(RoiTemplate.cropField(plate, f), f.kind) }
                val row = RecordStore.Row(model = values.getOrElse(0) { "" }, serial = values.getOrElse(1) { "" },
                    time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date()), image = tag)
                store.append(row)
                mainHandler.post {
                    overlayImage.setImageBitmap(overlay)
                    resultText.text = "型号：${row.model}\n产品编号：${row.serial}"
                    status("第 ${store.size()} 行 · ${if (quad != null) "绿框已定位" else "⚠ 未找到绿框，按整图缩放"} · ${engine.engineName}")
                    if (row.model.isEmpty() || row.serial.isEmpty()) toast("有字段未识别，可用\"校准区域\"调整红框")
                    busy = false
                }
            } catch (t: Throwable) { mainHandler.post { status("处理失败：${t.message}"); busy = false } }
        }
    }

    private fun exportXlsx(uri: Uri) {
        try { contentResolver.openOutputStream(uri)?.use { store.writeXlsx(it) } ?: throw IllegalStateException("无法打开输出流"); toast("已导出 ${store.size()} 行（两列）"); status("已导出 XLSX：${store.size()} 行 × 2 列") }
        catch (t: Throwable) { toast("导出失败：${t.message}") }
    }

    private fun showTable() {
        val tv = TextView(this).apply { text = store.csvText().removePrefix("\uFEFF"); textSize = 13f; setTextColor(Color.parseColor("#111111")); setPadding(dp(16), dp(12), dp(16), dp(12)) }
        AlertDialog.Builder(this).setTitle("记录（${store.size()} 行 × 2 列）").setView(ScrollView(this).apply { addView(tv) }).setPositiveButton("关闭", null).show()
    }

    private fun lastRowText(): String { val last = store.all().lastOrNull() ?: return "型号：—\n产品编号：—"; return "型号：${last.model}\n产品编号：${last.serial}" }
    private fun status(s: String) { statusText.text = s }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun decodeFileSampled(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var s = 1; while (max(bounds.outWidth, bounds.outHeight) / s > 2400) s *= 2
        val o = BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val b = BitmapFactory.decodeFile(file.absolutePath, o) ?: return null
        return rotateByExif(b, ExifInterface(file.absolutePath))
    }

    private fun decodeUriSampled(uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var s = 1; while (max(bounds.outWidth, bounds.outHeight) / s > 2400) s *= 2
        val o = BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val b = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) } ?: return null
        val exif = runCatching { contentResolver.openInputStream(uri)?.use { ExifInterface(it) } }.getOrNull()
        return if (exif != null) rotateByExif(b, exif) else b
    }

    private fun rotateByExif(b: Bitmap, e: ExifInterface): Bitmap {
        val deg = when (e.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f; ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> 0f
        }
        if (deg == 0f) return b
        val m = Matrix().apply { postRotate(deg) }; return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    override fun onDestroy() { super.onDestroy(); engine.close(); cameraExecutor.shutdown(); workExecutor.shutdown() }
}
