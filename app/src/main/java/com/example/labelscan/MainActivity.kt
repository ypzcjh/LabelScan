package com.example.labelscan

import android.Manifest
import android.os.SystemClock.elapsedRealtime
import androidx.camera.core.UseCaseGroup
import androidx.core.view.doOnLayout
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
    @Volatile private var template: Template = RoiTemplate.DEFAULT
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

    private val gate = ScanGate()
    private var box: RectF? = null
    private var anchor: RectF? = null
    private var focusing = false
    private var afToken = 0
    private var afState = "连续对焦"
    private var nextFocus = 0L
    private var lastFrame = 0L
    private var lastAnalysis = 0L
    private var ready = false
    private var rearm = true
    private var absentSince = 0L
    private var cameraInfo: androidx.camera.core.CameraInfo? = null
    private val pending = java.util.ArrayDeque<Uri>()

    // 自动模式：开关（是否启用自动拍照）+ 运行状态（启动/停止）
    private var autoModeSwitch: Switch? = null
    private var autoRunButton: Button? = null
    private val autoModeEnabled = AtomicBoolean(false)
    private val autoRunning = AtomicBoolean(false)
    private var lastAutoCaptureAt = 0L

    private val requestCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else status("需要相机权限才能拍照；仍可从相册导入图片")
    }
    private val pickImages = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        pending.addAll(uris); if (!busy) finishItem()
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
            scaleType = PreviewView.ScaleType.FILL_CENTER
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
                    if (!busy) focusAt(e.x/w, e.y/h, true)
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
                    autoRunning.set(true); gate.reset(); rearm = true
                    updateAutoButton()
                    status("自动模式已开启，检测到铭牌将自动拍照")
                } else {
                    autoRunning.set(false)
                    gate.reset()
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
                if (now) { gate.reset(); rearm = true }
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
        overlayImage.layoutParams.height = dp(70)
        root.addView(overlayImage)
        resultText = TextView(this).apply {
            textSize = 17f; setTextColor(Color.parseColor("#111111"))
            setPadding(dp(14), dp(6), dp(14), dp(4)); text = "型号：—\n产品编号：—"
        }
        root.addView(resultText)
        statusText = TextView(this).apply {
            textSize = 12f; setLines(2); setTextColor(Color.parseColor("#5A6472"))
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

    private fun startCamera() = previewView.doOnLayout { bindCamera() }

    private fun bindCamera() {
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
                    .setTargetResolution(android.util.Size(960, 720))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()
                analysis.setAnalyzer(analysisExecutor) { proxy -> analyzeFrame(proxy) }
                provider.unbindAll()
                val group = UseCaseGroup.Builder().setViewPort(requireNotNull(previewView.viewPort))
                    .addUseCase(preview).addUseCase(requireNotNull(imageCapture)).addUseCase(analysis).build()
                val cam = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, group)
                cameraInfo = cam.cameraInfo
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
            } catch (t: Throwable) { status("相机启动失败：${t.message}") }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyzeFrame(proxy: ImageProxy) {
        try {
            val now = elapsedRealtime()
            if (busy || now-lastAnalysis < 85) return
            lastAnalysis = now
            val frame = PlateTracker(proxy)
            val detected = runCatching { CvPlateTracker.detect(frame) }
            val rect = detected.getOrNull() ?: frame.guide()
            val sample = frame.sample(rect, template.fields)
            val mode = when {
                !BuildConfig.USE_OPENCV -> "A 定框"
                detected.isFailure -> "B 找边异常，定框"
                detected.getOrNull() == null -> "B 未找到边，定框"
                else -> "B 找到边框"
            }
            mainHandler.post {
                if (!busy && !isFinishing && !isDestroyed && elapsedRealtime()-now < 350 &&
                    lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    updateScan(rect, sample, now, mode)
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("LabelScan", "analysis", e)
            mainHandler.post { gate.reset(); ready=false; status("分析异常：${e.javaClass.simpleName}") }
        } finally { proxy.close() }
    }

    private fun updateScan(r: RectF, s: ScanSample, now: Long, mode: String) {
        lastFrame = now; box = r
        val a = anchor
        if (a == null || kotlin.math.abs(a.centerX()-r.centerX()) > .024f ||
            kotlin.math.abs(a.centerY()-r.centerY()) > .024f || kotlin.math.abs(a.width()-r.width()) > .035f ||
            kotlin.math.abs(a.height()-r.height()) > .035f) {
            gate.reset(); anchor = r
        }
        if (s.detail < 8) {
            if (absentSince == 0L) absentSince = now
            if (now-absentSince > 700) rearm = true
        } else absentSince = 0L
        if (s.detail < 24 && !focusing && now >= nextFocus) focusField(r)
        ready = gate.accept(now,s,!focusing)
        guideView.setLockedBox(r,ready)
        val hint = when {
            focusing -> "正在对焦"
            !rearm && autoRunning.get() -> "移开铭牌再扫，或停止后启动"
            ready -> "画面稳定"
            s.detail < 24 -> "对齐两行字，过近请后退"
            else -> "请保持稳定"
        }
        guideView.setZoomText(String.format(Locale.US,"%.1fx",currentZoom))
        status("$mode · $afState · 细节 ${s.detail} · $hint")
        if (autoRunning.get() && ready && rearm && now-lastAutoCaptureAt > 2500) {
            lastAutoCaptureAt = now; rearm = false; takePhoto()
        }
    }

    private fun focusField(r: RectF) {
        val f = template.fields.first()
        focusAt(r.left+r.width()*(f.u0+f.u1)/2,r.top+r.height()*(f.v0+f.v1)/2,false)
    }

    private fun focusAt(nx: Float, ny: Float, manual: Boolean) {
        val cc = cameraControl ?: return
        val x = nx*previewView.width; val y = ny*previewView.height
        nextFocus = elapsedRealtime() + if (manual) 6500 else 4200
        val token = ++afToken
        gate.reset(); ready = false; focusing = true
        guideView.showFocus(x,y)
        fun finish(message: String) {
            if (token != afToken || !focusing) return
            focusing = false; afState = message; guideView.focusDone()
        }
        try {
            val pt = previewView.meteringPointFactory.createPoint(x,y,.14f)
            val action = FocusMeteringAction.Builder(pt,FocusMeteringAction.FLAG_AF)
                .setAutoCancelDuration(3,java.util.concurrent.TimeUnit.SECONDS).build()
            if (cameraInfo?.isFocusMeteringSupported(action) != true) { finish("使用默认对焦"); return }
            afState = "对焦中"
            val future = cc.startFocusAndMetering(action)
            future.addListener({
                val ok = runCatching { future.get().isFocusSuccessful }.getOrDefault(false)
                finish(if (ok) "对焦反馈成功" else "未确认合焦")
            }, ContextCompat.getMainExecutor(this))
            mainHandler.postDelayed({ finish("对焦超时") },3100)
        } catch (e: Exception) { finish("使用默认对焦") }
    }

    private fun applyZoom(target: Float) {
        val cc = cameraControl ?: return
        val zs = zoomState ?: return
        val clamped = target.coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
        if (busy) return
        resetScan(); nextFocus = elapsedRealtime()+450
        cc.setZoomRatio(clamped)
        currentZoom = clamped
        guideView.setZoomText(String.format(Locale.US, "%.1fx", clamped))
        getSharedPreferences("labelscan", MODE_PRIVATE).edit().putFloat("zoom_ratio", clamped).apply()
    }

    private fun takePhoto() {
        if (busy) { toast("正在处理上一张，请稍候"); return }
        val cap = imageCapture ?: run { toast("相机未就绪"); return }
        val region = box
        if (region == null || elapsedRealtime()-lastFrame > 500) { toast("等待相机画面"); return }
        if (focusing) { toast("对焦中，请稍后按快门"); return }
        busy = true; gate.reset()
        val dir = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "captures").apply { mkdirs() }
        val file = File(dir, "IMG_${System.currentTimeMillis()}.jpg")
        cap.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), cameraExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) { process({ decodeFileSampled(file) }, file.name, region) }
            override fun onError(e: ImageCaptureException) { mainHandler.post { rearm = true; finishItem(); status("拍照失败：${e.message}") } }
        })
    }

    private fun finishItem() {
        busy = false; gate.reset(); ready = false
        val uri = pending.pollFirst() ?: return
        process({ decodeUriSampled(uri) }, "相册图片")
    }

    private fun process(loader: () -> Bitmap?, tag: String, region: RectF? = null) {
        busy = true; mainHandler.post { status("识别中：$tag") }
        workExecutor.execute {
            try {
                val src = loader() ?: throw IllegalStateException("图片解码失败")
                val quad = if (region == null) PlateLocator.locate(src) else null
                val plate = when {
                    region != null -> {
                        val x = (region.left*src.width).toInt().coerceIn(0,src.width-1)
                        val y = (region.top*src.height).toInt().coerceIn(0,src.height-1)
                        Bitmap.createBitmap(src,x,y,(region.width()*src.width).toInt().coerceIn(1,src.width-x),
                            (region.height()*src.height).toInt().coerceIn(1,src.height-y))
                    }
                    quad != null -> PlateLocator.warp(src,quad)
                    else -> src
                }
                val plateFile = File(cacheDir, "last_plate.png")
                FileOutputStream(plateFile).use { plate.compress(Bitmap.CompressFormat.PNG, 100, it) }
                RoiTemplate.setLastPlatePath(this, plateFile.absolutePath)
                val overlay = PlateLocator.overlay(plate, template)
                val values = template.fields.map { f -> engine.recognize(RoiTemplate.cropField(plate, f), f.kind) }
                val row = RecordStore.Row(model = values.getOrElse(0) { "" }, serial = values.getOrElse(1) { "" }, time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date()), image = tag)

                mainHandler.post {
                    overlayImage.setImageBitmap(overlay)
                    resultText.text = "型号：${row.model}\n产品编号：${row.serial}"
                    askConfirmOrRetake(row,region != null || quad != null)
                }
            } catch (t: Throwable) { mainHandler.post { status("处理失败：${t.message}"); finishItem() } }
        }
    }

    private fun askConfirmOrRetake(row: RecordStore.Row, located: Boolean) {
        AlertDialog.Builder(this)
            .setTitle(if (located) "识别结果确认" else "未定位，请核对或重拍")
            .setMessage("型号：${row.model}\n产品编号：${row.serial}\n\n点确认将自动保存到 Excel")
            .setPositiveButton("确认") { _, _ ->
                store.append(row)
                val ok = store.autoSaveXlsx()
                status("第 ${store.size()} 行 · ${if (located) "按框裁剪" else "相册原图"} · 已自动保存 Excel${if (ok) "" else "(失败)"}")
                if (row.model.isEmpty() || row.serial.isEmpty()) toast("有字段未识别，可用「校准区域」调整红框")
                finishItem()
            }
            .setNeutralButton("编辑") { _, _ -> editThenSave(row) }
            .setNegativeButton("重拍") { _, _ ->
                rearm = true; status("已取消，请重新拍摄"); overlayImage.setImageBitmap(null); resultText.text = "型号：—\n产品编号：—"; finishItem()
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
                finishItem()
            }
            .setNegativeButton("取消") { _, _ -> finishItem() }
            .setOnCancelListener { finishItem() }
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

    private fun resetScan() {
        ++afToken; focusing = false; afState = "连续对焦"; cameraControl?.cancelFocusAndMetering()
        guideView.focusDone(); guideView.setLockedBox(null)
        box = null; anchor = null; gate.reset(); ready = false
    }
    override fun onPause() { resetScan(); super.onPause() }
    override fun onDestroy() {
        super.onDestroy(); cameraExecutor.shutdown(); analysisExecutor.shutdown()
        workExecutor.execute { engine.close() }; workExecutor.shutdown()
    }
}
