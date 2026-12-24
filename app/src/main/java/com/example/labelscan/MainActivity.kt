package com.example.labelscan

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.ZoomState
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
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlayImage: ImageView
    private lateinit var resultText: TextView
    private lateinit var statusText: TextView
    private lateinit var guideView: GuideOverlayView
    private lateinit var engine: OcrEngine
    private lateinit var store: RecordStore
    private var template: Template = RoiTemplate.DEFAULT
    private var imageCapture: ImageCapture? = null
    private var cameraControl: CameraControl? = null
    private var zoomState: ZoomState? = null
    private var currentZoom = 1f
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val workExecutor = Executors.newSingleThreadExecutor()
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var busy = false

    // 连续自动对焦 + 失败重试
    private var autoFocusRunning = false
    private var focusRetries = 0
    private val autoFocusRunnable = object : Runnable {
        override fun run() {
            if (!autoFocusRunning) return
            triggerAutoFocus(silent = true)
            mainHandler.postDelayed(this, 1200)
        }
    }

    // 自动模式：开关（是否启用自动拍照）+ 运行状态（启动/停止）
    private var autoModeSwitch: Switch? = null
    private var autoRunButton: Button? = null
    private val autoModeEnabled = AtomicBoolean(false)
    private val autoRunning = AtomicBoolean(false)
    private var stableFrames = 0
    private var lastAutoCaptureAt = 0L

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
        guideView.setBars(template.fields)
        status("区域模板已更新：${template.fields.joinToString { it.label }}")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = RecordStore(this)
        template = RoiTemplate.load(this)
        engine = OcrEngine(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#F5F6F8")) }

        val previewBox = FrameLayout(this).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        previewBox.addView(previewView)
        guideView = GuideOverlayView(this).apply { setBars(template.fields) }
        previewBox.addView(guideView)

        // 手势：点击对焦 + 双指捏合缩放
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val w = previewView.width.toFloat(); val h = previewView.height.toFloat()
                if (w > 0 && h > 0) {
                    guideView.showFocus(e.x, e.y)
                    focusAt(e.x / w, e.y / h, true)
                    mainHandler.postDelayed({ guideView.focusDone() }, 500)
                }
                return true
            }
            override fun onDown(e: MotionEvent): Boolean = true
        })
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(scaleDetector: ScaleGestureDetector): Boolean {
                applyZoom(currentZoom * scaleDetector.scaleFactor)
                return true
            }
        })
        previewView.setOnTouchListener { _, ev ->
            scaleDetector.onTouchEvent(ev)
            gestureDetector.onTouchEvent(ev)
            true
        }

        // 右侧竖排变焦控制
        val zoomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL).apply { setMargins(0, 0, dp(8), 0) }
        }
        fun zoomButton(label: String, delta: Float) {
            zoomBar.addView(Button(this).apply {
                text = label; isAllCaps = false; textSize = 20f
                layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply { setMargins(0, dp(4), 0, dp(4)) }
                setOnClickListener { applyZoom(currentZoom + delta) }
            })
        }
        zoomButton("+", 0.5f)
        zoomButton("-", -0.5f)
        previewBox.addView(zoomBar)
        root.addView(previewBox)

        // ===== 顶部自动模式条 =====
        val autoRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setBackgroundColor(Color.parseColor("#1E4E8C"))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        autoRow.addView(TextView(this).apply {
            text = "自动模式"; setTextColor(Color.WHITE); textSize = 15f
        })
        autoModeSwitch = Switch(this).apply {
            isChecked = false
            setOnCheckedChangeListener { _, checked ->
                autoModeEnabled.set(checked)
                if (checked) {
                    // 打开自动模式即默认启动
                    autoRunning.set(true)
                    updateAutoButton()
                    status("自动模式已开启，检测到铭牌将自动拍照")
                } else {
                    autoRunning.set(false)
                    stableFrames = 0
                    updateAutoButton()
                    status("自动模式已关闭，请用圆形按钮手动拍照")
                }
            }
        }
        autoRow.addView(autoModeSwitch, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        autoRunButton = Button(this).apply {
            text = "启动"; isAllCaps = false; textSize = 13f
            setOnClickListener {
                if (!autoModeEnabled.get()) { toast("请先打开「自动模式」开关"); return@setOnClickListener }
                val now = !autoRunning.get()
                autoRunning.set(now)
                if (now) stableFrames = 0
                updateAutoButton()
                status(if (now) "自动拍照已启动" else "自动拍照已停止")
            }
        }
        autoRow.addView(autoRunButton)
        root.addView(autoRow)

        overlayImage = ImageView(this).apply {
            setBackgroundColor(Color.parseColor("#1A1A1A")); scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(110))
        }
        root.addView(overlayImage)
        resultText = TextView(this).apply {
            textSize = 17f; setTextColor(Color.parseColor("#111111"))
            setPadding(dp(14), dp(6), dp(14), dp(4)); text = "型号：—\n产品编号：—"
        }
        root.addView(resultText)
        statusText = TextView(this).apply {
            textSize = 12f; setTextColor(Color.parseColor("#5A6472"))
            setPadding(dp(14), 0, dp(14), dp(6)); text = "初始化中…"
        }
        root.addView(statusText)

        // ===== 底部操作区：圆形拍照按钮 + 两排按钮 =====
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#FFFFFF"))
            setPadding(dp(8), dp(6), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val shootRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        shootRow.addView(View(this), LinearLayout.LayoutParams(0, dp(72), 1f))
        val shutter = Button(this).apply {
            text = ""; isAllCaps = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1565C0"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(72), dp(72))
            setOnClickListener { takePhoto() }
        }
        shootRow.addView(shutter)
        shootRow.addView(View(this), LinearLayout.LayoutParams(0, dp(72), 1f))
        bottom.addView(shootRow)

        fun gridRow(labels: List<Pair<String, () -> Unit>>) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
            labels.forEach { (label, action) ->
                row.addView(Button(this).apply {
                    text = label; isAllCaps = false; textSize = 12f
                    setPadding(0, dp(6), 0, dp(6))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
                    setOnClickListener { action() }
                })
            }
            bottom.addView(row)
        }
        gridRow(listOf(
            "相册批量" to { pickImages.launch("image/*") },
            "校准区域" to { calibrate.launch(Intent(this, CalibrationActivity::class.java)) },
            "历史" to { showHistory() },
            "查看表格" to { showTable() }
        ))
        gridRow(listOf(
            "导出 Excel" to { createXlsx.launch("铭牌记录.xlsx") },
            "分享" to { shareCurrent() },
            "撤销" to { store.deleteLast(); store.autoSaveXlsx(); refreshStatus(); resultText.text = lastRowText() },
            "清空" to {
                AlertDialog.Builder(this).setTitle("清空记录").setMessage("将删除全部 ${store.size()} 行记录，不可恢复。")
                    .setPositiveButton("清空") { _, _ -> store.clear(); store.autoSaveXlsx(); refreshStatus(); resultText.text = "型号：—\n产品编号：—" }
                    .setNegativeButton("取消", null).show()
            }
        ))
        root.addView(bottom)
        setContentView(root)

        workExecutor.execute {
            engine.init()
            if (BuildConfig.USE_OPENCV) CvPlateTracker.init()
            mainHandler.post {
                status("就绪 · ${engine.engineName} · 已有 ${store.size()} 行")
                store.all().lastOrNull()?.let { resultText.text = "型号：${it.model}\n产品编号：${it.serial}" }
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera() else requestCamera.launch(Manifest.permission.CAMERA)
    }

    private fun updateAutoButton() {
        autoRunButton?.text = if (autoRunning.get()) "停止" else "启动"
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setTargetRotation(previewView.display?.rotation ?: Surface.ROTATION_0)
                    .build()
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()
                analysis.setAnalyzer(analysisExecutor) { proxy -> analyzeFrame(proxy) }
                provider.unbindAll()
                val cam = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture, analysis)
                cameraControl = cam.cameraControl
                zoomState = cam.cameraInfo.zoomState.value
                val saved = getSharedPreferences("labelscan", MODE_PRIVATE).getFloat("zoom_ratio", 1f)
                val zs = zoomState
                if (zs != null) {
                    val target = saved.coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
                    if (target > 1.01f) cam.cameraControl.setZoomRatio(target)
                    currentZoom = target
                    guideView.setZoomText(String.format(Locale.US, "%.1fx", target))
                }
                cam.cameraInfo.zoomState.observe(this) { z ->
                    zoomState = z; currentZoom = z.zoomRatio
                    guideView.setZoomText(String.format(Locale.US, "%.1fx", z.zoomRatio))
                }
                autoFocusRunning = true
                mainHandler.post(autoFocusRunnable)
            } catch (t: Throwable) { status("相机启动失败：${t.message}") }
        }, ContextCompat.getMainExecutor(this))
    }

    /** 实时帧分析：检测铭牌区域 → 更新框 → 稳定则自动拍照（仅自动模式启动时） */
    private fun analyzeFrame(proxy: ImageProxy) {
        try {
            val box: PlateTracker.Box? = if (BuildConfig.USE_OPENCV) {
                CvPlateTracker.detect(proxy)?.let { PlateTracker.Box(it.left, it.top, it.right, it.bottom) }
            } else {
                PlateTracker.detect(proxy)
            }
            if (box != null) {
                val rot = proxy.imageInfo.rotationDegrees
                val mapped = PlateTracker.rotateToPortrait(box, rot)
                val rect = RectF(mapped.left, mapped.top, mapped.right, mapped.bottom)
                mainHandler.post { guideView.setLockedBox(rect) }
                if (autoModeEnabled.get() && autoRunning.get()) {
                    stableFrames++
                    val now = System.currentTimeMillis()
                    if (stableFrames >= 12 && now - lastAutoCaptureAt > 4000 && !busy) {
                        lastAutoCaptureAt = now
                        stableFrames = 0
                        mainHandler.post { if (!busy && autoRunning.get()) takePhoto() }
                    }
                }
            } else {
                stableFrames = 0
                mainHandler.post { guideView.setLockedBox(null) }
            }
        } catch (t: Throwable) {
            /* ignore */
        } finally {
            proxy.close()
        }
    }

    private fun triggerAutoFocus(silent: Boolean) {
        val cc = cameraControl ?: return
        try {
            val factory = previewView.meteringPointFactory
            val point = factory.createPoint(previewView.width / 2f, previewView.height / 2f)
            val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                .setAutoCancelDuration(1, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            val future = cc.startFocusAndMetering(action)
            future.addListener({
                try {
                    val result = future.get()
                    if (result.isFocusSuccessful) {
                        focusRetries = 0
                    } else if (focusRetries < 2) {
                        focusRetries++
                        mainHandler.postDelayed({ triggerAutoFocus(silent) }, 400)
                    } else {
                        focusRetries = 0
                        if (!silent) toast("对焦失败，请调整距离/光线")
                        status("对焦失败，请靠近一点或增加光线")
                    }
                } catch (t: Throwable) { /* ignore */ }
            }, ContextCompat.getMainExecutor(this))
        } catch (t: Throwable) { /* ignore */ }
    }

    private fun focusAt(nx: Float, ny: Float, silent: Boolean = false) {
        val cc = cameraControl ?: return
        try {
            val factory = previewView.meteringPointFactory
            val point = factory.createPoint(nx * previewView.width, ny * previewView.height)
            val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE).build()
            cc.startFocusAndMetering(action)
            if (!silent) toast("已对焦")
        } catch (t: Throwable) { /* ignore */ }
    }

    private fun applyZoom(target: Float) {
        val cc = cameraControl ?: return
        val zs = zoomState ?: return
        val clamped = target.coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
        cc.setZoomRatio(clamped)
        currentZoom = clamped
        guideView.setZoomText(String.format(Locale.US, "%.1fx", clamped))
        getSharedPreferences("labelscan", MODE_PRIVATE).edit().putFloat("zoom_ratio", clamped).apply()
    }

    private fun takePhoto() {
        if (busy) { toast("正在处理上一张，请稍候"); return }
        val cap = imageCapture ?: run { toast("相机未就绪"); return }
        focusAt(0.5f, 0.5f, true)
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
                val plate = if (quad != null) PlateLocator.warp(src, quad) else Bitmap.createScaledBitmap(src, PlateLocator.PLATE_W, PlateLocator.PLATE_H, true)
                val plateFile = File(cacheDir, "last_plate.png")
                FileOutputStream(plateFile).use { plate.compress(Bitmap.CompressFormat.PNG, 100, it) }
                RoiTemplate.setLastPlatePath(this, plateFile.absolutePath)
                val overlay = PlateLocator.overlay(plate, template)
                val values = template.fields.map { f -> engine.recognize(RoiTemplate.cropField(plate, f), f.kind) }
                val row = RecordStore.Row(model = values.getOrElse(0) { "" }, serial = values.getOrElse(1) { "" }, time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date()), image = tag)

                mainHandler.post {
                    overlayImage.setImageBitmap(overlay)
                    resultText.text = "型号：${row.model}\n产品编号：${row.serial}"
                    if (quad != null) {
                        askConfirmOrRetake(row, quad != null)
                    } else {
                        store.append(row); store.autoSaveXlsx()
                        status("第 ${store.size()} 行 · ⚠ 未找到绿框，按整图缩放 · ${engine.engineName}")
                        if (row.model.isEmpty() || row.serial.isEmpty()) toast("有字段未识别，可用「校准区域」调整红框")
                        busy = false
                    }
                }
            } catch (t: Throwable) { mainHandler.post { status("处理失败：${t.message}"); busy = false } }
        }
    }

    private fun askConfirmOrRetake(row: RecordStore.Row, located: Boolean) {
        AlertDialog.Builder(this)
            .setTitle("识别结果确认")
            .setMessage("型号：${row.model}\n产品编号：${row.serial}\n\n点确认将自动保存到 Excel")
            .setPositiveButton("确认") { _, _ ->
                store.append(row)
                val ok = store.autoSaveXlsx()
                status("第 ${store.size()} 行 · ${if (located) "已定位" else "整图缩放"} · 已自动保存 Excel${if (ok) "" else "(失败)"}")
                if (row.model.isEmpty() || row.serial.isEmpty()) toast("有字段未识别，可用「校准区域」调整红框")
                busy = false
            }
            .setNeutralButton("编辑") { _, _ -> editThenSave(row) }
            .setNegativeButton("重拍") { _, _ ->
                status("已取消，请重新拍摄"); overlayImage.setImageBitmap(null); resultText.text = "型号：—\n产品编号：—"; busy = false
            }
            .setCancelable(false)
            .show()
    }

    private fun editThenSave(row: RecordStore.Row) {
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(4)) }
        val etModel = EditText(this).apply { hint = "型号"; setText(row.model) }
        val etSerial = EditText(this).apply { hint = "产品编号"; setText(row.serial) }
        container.addView(etModel); container.addView(etSerial)
        AlertDialog.Builder(this).setTitle("编辑识别结果").setView(container)
            .setPositiveButton("保存") { _, _ ->
                val updated = row.copy(model = etModel.text.toString().trim(), serial = etSerial.text.toString().trim())
                store.append(updated); store.autoSaveXlsx()
                resultText.text = "型号：${updated.model}\n产品编号：${updated.serial}"
                status("第 ${store.size()} 行 · 已保存")
                busy = false
            }
            .setNegativeButton("取消") { _, _ -> busy = false }
            .setOnCancelListener { busy = false }
            .show()
    }

    private fun exportXlsx(uri: Uri) {
        try {
            contentResolver.openOutputStream(uri)?.use { store.writeXlsx(it) } ?: throw IllegalStateException("无法打开输出流")
            toast("已导出 ${store.size()} 行"); status("已导出 XLSX：${store.size()} 行")
        } catch (t: Throwable) { toast("导出失败：${t.message}") }
    }

    private fun shareCurrent() {
        val f = store.autoXlsxFile
        if (!f.exists()) { store.autoSaveXlsx() }
        if (f.exists()) {
            runCatching { startActivity(Intent.createChooser(store.shareXlsxIntent(), "分享 Excel")) }
                .onFailure { runCatching { startActivity(Intent.createChooser(store.shareCsvIntent(), "分享 CSV")) }.onFailure { toast("分享失败：${it.message}") } }
        } else {
            runCatching { startActivity(Intent.createChooser(store.shareCsvIntent(), "分享 CSV")) }.onFailure { toast("分享失败：${it.message}") }
        }
    }

    private fun showHistory() {
        val rows = store.all()
        if (rows.isEmpty()) { toast("暂无记录"); return }
        val items = rows.mapIndexed { i, r -> "${i + 1}. ${r.model} / ${r.serial}  (${r.time})" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("历史记录（${rows.size} 条，点某条可删除）")
            .setItems(items) { _, which ->
                AlertDialog.Builder(this).setTitle("删除这一条？").setMessage(items[which])
                    .setPositiveButton("删除") { _, _ -> store.deleteAt(which); store.autoSaveXlsx(); refreshStatus(); toast("已删除第 ${which + 1} 条") }
                    .setNegativeButton("取消", null).show()
            }
            .setNegativeButton("关闭", null).show()
    }

    private fun showTable() {
        val tv = TextView(this).apply { text = store.csvText().removePrefix("\uFEFF"); textSize = 13f; setTextColor(Color.parseColor("#111111")); setPadding(dp(16), dp(12), dp(16), dp(12)) }
        AlertDialog.Builder(this).setTitle("记录（${store.size()} 行）").setView(ScrollView(this).apply { addView(tv) }).setPositiveButton("关闭", null).show()
    }

    private fun lastRowText(): String { val last = store.all().lastOrNull() ?: return "型号：—\n产品编号：—"; return "型号：${last.model}\n产品编号：${last.serial}" }
    private fun refreshStatus() { status("就绪 · ${engine.engineName} · 已有 ${store.size()} 行") }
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
        if (deg == 0f) return b; val m = Matrix().apply { postRotate(deg) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    override fun onDestroy() { autoFocusRunning = false; mainHandler.removeCallbacks(autoFocusRunnable); super.onDestroy(); engine.close(); cameraExecutor.shutdown(); workExecutor.shutdown(); analysisExecutor.shutdown() }
}
