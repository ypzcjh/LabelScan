package com.example.labelscan.pro

import android.graphics.*
import android.hardware.camera2.*
import android.os.*
import android.view.*
import androidx.activity.ComponentActivity
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CameraController(private val host: ComponentActivity) {
    private val main = ContextCompat.getMainExecutor(host)
    private val io = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val prefs = host.getSharedPreferences("camera",0)
    private val policy = FocusPolicy()
    private var camera: androidx.camera.core.Camera? = null
    private var shot: ImageCapture? = null
    private var provider: ProcessCameraProvider? = null
    private var view: PreviewView? = null
    private var generation = 0
    private var focusEpoch = 0
    private var desired = 1f
    var zoom by mutableFloatStateOf(1f)
    var maximum by mutableFloatStateOf(1f)
    var hint by mutableStateOf("启动相机…")
    var af by mutableStateOf("等候镜头反馈")
    var point by mutableStateOf<PointF?>(null)
    var locked by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var flash by mutableStateOf(false)
    var hasFlash by mutableStateOf(false)
    var review by mutableStateOf<Bitmap?>(null)
    var photoSize by mutableStateOf("")
    var file by mutableStateOf<File?>(null)
    var ready by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var diagnostics by mutableStateOf(false)
    private var afScanning = false
    private var waitAf = false
    private var afMiss = false
    private var force = false
    private val defaultHint = "点文字对焦 · 长按锁焦"

    fun attach(v: PreviewView) {
        view = v
        v.scaleType = PreviewView.ScaleType.FILL_CENTER
        v.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        val scale = ScaleGestureDetector(host,object: ScaleGestureDetector.SimpleOnScaleGestureListener(){
            override fun onScale(d: ScaleGestureDetector): Boolean { changeZoom(desired*d.scaleFactor); return true }
        })
        val taps = GestureDetector(host,object: GestureDetector.SimpleOnGestureListener(){
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean { focus(e.x,e.y,false); return true }
            override fun onLongPress(e: MotionEvent) { focus(e.x,e.y,true) }
        })
        v.setOnTouchListener { _,e -> scale.onTouchEvent(e); taps.onTouchEvent(e); true }
        v.doOnLayout { bind() }
    }

    @androidx.annotation.OptIn(markerClass = [ExperimentalCamera2Interop::class])
    fun bind() {
        val v = view ?: return
        val id = ++generation
        failed = false; ready = false; hint = "连接后置相机…"
        val future = ProcessCameraProvider.getInstance(host)
        future.addListener({
            if (id != generation || host.isDestroyed) return@addListener
            try {
                val p = future.get(); provider = p
                val builder = Preview.Builder()
                Camera2Interop.Extender(builder).setSessionCaptureCallback(object: CameraCaptureSession.CaptureCallback(){
                    private var prev = -1
                    override fun onCaptureCompleted(session: CameraCaptureSession,request: CaptureRequest,result: TotalCaptureResult) {
                        val state = result.get(CaptureResult.CONTROL_AF_STATE) ?: return
                        if (prev == state) return
                        prev = state
                        main.execute { if (id == generation) onAf(state) }
                    }
                })
                val preview = builder.build().also { it.setSurfaceProvider(v.surfaceProvider) }
                val cap = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setTargetRotation(v.display?.rotation ?: Surface.ROTATION_0).build()
                val group = UseCaseGroup.Builder().setViewPort(requireNotNull(v.viewPort))
                    .addUseCase(preview).addUseCase(cap).build()
                p.unbindAll()
                val cam = p.bindToLifecycle(host,CameraSelector.DEFAULT_BACK_CAMERA,group)
                camera = cam; shot = cap; hasFlash = cam.cameraInfo.hasFlashUnit()
                cam.cameraInfo.torchState.observe(host) { if (id == generation) flash = it == 1 }
                cam.cameraInfo.zoomState.observe(host) { if (id == generation) { zoom = it.zoomRatio; maximum = it.maxZoomRatio } }
                var restored = false
                v.previewStreamState.observe(host) { state ->
                    if (generation == id) {
                        ready = state == PreviewView.StreamState.STREAMING
                        if (ready && !restored) {
                            restored = true; hint = defaultHint
                            changeZoom(prefs.getFloat("zoom",1f))
                        }
                    }
                }
            } catch (e: Exception) { failed = true; hint = "相机启动失败：${e.message}" }
        },main)
    }

    private fun onAf(state: Int) {
        afScanning = state == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN || state == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN
        afMiss = state == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED || state == CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED
        af = when (state) {
            CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED -> "合焦 · 保持中"
            CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED -> "连续对焦 · 已合焦"
            else -> when { afScanning -> "正在对焦"; afMiss -> "未合焦 · 请稍后退"; else -> "镜头未报告合焦" }
        }
        if (waitAf && !afScanning) {
            waitAf = false
            if (!afMiss && (state == 2 || state == 4)) capture() else warn()
        }
    }
    private fun warn() { force = true; hint = "未确认合焦 · 再按一次可强拍" }
    fun reset() {
        ++focusEpoch; waitAf = false; force = false; policy.reset(); locked = false; point = null
        camera?.cameraControl?.cancelFocusAndMetering(); hint = defaultHint
    }
    private fun focus(x: Float,y: Float,hold: Boolean) {
        val cam = camera ?: return; val v = view ?: return
        if (busy || !ready || review != null) return
        reset()
        val epoch = focusEpoch
        val pt = v.meteringPointFactory.createPoint(x,y,.12f)
        val builder = FocusMeteringAction.Builder(pt,FocusMeteringAction.FLAG_AF)
        if (hold) builder.disableAutoCancel() else builder.setAutoCancelDuration(4,TimeUnit.SECONDS)
        val action = builder.build()
        if (!cam.cameraInfo.isFocusMeteringSupported(action)) { hint = "不支持点按对焦，使用相机默认模式"; return }
        val token = policy.begin(); point = PointF(x/v.width,y/v.height); hint = "正在对焦…"
        fun complete(ok: Boolean) {
            if (!policy.current(token)) return
            val shoot = policy.finish(token,ok,hold); locked = policy.locked
            if (!ok) { reset(); warn(); return }
            hint = if (hold) "已锁焦 · 点击解锁可恢复连续对焦" else "点按合焦成功"
            if (!hold) handler.postDelayed({ if (epoch == focusEpoch && !busy) { point = null; hint = defaultHint } },4000)
            if (shoot) capture()
        }
        try {
            val f = cam.cameraControl.startFocusAndMetering(action)
            f.addListener({ complete(runCatching { f.get().isFocusSuccessful }.getOrDefault(false)) },main)
            handler.postDelayed({ complete(false) },3200)
        } catch (e: Exception) { complete(false) }
    }
    fun changeZoom(value: Float) {
        val cam = camera ?: return; val z = cam.cameraInfo.zoomState.value ?: return
        if (busy || !ready || review != null) return
        if (locked || policy.pending || point != null || waitAf) reset()
        force = false
        val target = safeZoom(value,z.minZoomRatio,z.maxZoomRatio); desired = target
        val f = cam.cameraControl.setZoomRatio(target)
        f.addListener({ if (target == desired) runCatching { f.get() }.onSuccess {
            prefs.edit().putFloat("zoom",target).apply()
        }.onFailure { desired = zoom; hint = "倍率未生效，请重试" } },main)
    }
    fun light() {
        val cam = camera ?: return
        if (!hasFlash || busy) return
        val f = cam.cameraControl.enableTorch(!flash)
        f.addListener({ runCatching { f.get() }.onFailure { hint = "补光不可用" } },main)
    }
    fun shutter() {
        if (busy || !ready || review != null) return
        if (!policy.requestShot()) { hint = "合焦后拍摄"; return }
        if (!force && afScanning) {
            waitAf = true; hint = "等候镜头合焦…"
            val epoch = focusEpoch
            handler.postDelayed({ if (epoch == focusEpoch && waitAf) { waitAf = false; warn() } },1800)
        } else if (!force && afMiss) warn() else capture()
    }
    private fun capture() {
        val cap = shot ?: return
        if (!ready || busy || review != null || !host.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        busy = true; force = false; waitAf = false; hint = "正在拍摄…"
        val out = File(host.cacheDir,"sample-${System.currentTimeMillis()}.jpg")
        cap.takePicture(ImageCapture.OutputFileOptions.Builder(out).build(),main,object: ImageCapture.OnImageSavedCallback {
            override fun onError(e: ImageCaptureException) { busy = false; hint = "拍摄失败：${e.message}" }
            override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                if (host.isDestroyed) return
                if (flash) camera?.cameraControl?.enableTorch(false)
                io.execute {
                    val result = runCatching {
                        val path = out.absolutePath
                        val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(path,opt)
                        val degrees = ExifInterface(path).rotationDegrees
                        val size = if (degrees%180 == 0) "${opt.outWidth} × ${opt.outHeight}" else "${opt.outHeight} × ${opt.outWidth}"
                        opt.inJustDecodeBounds = false; opt.inSampleSize = 1
                        while (maxOf(opt.outWidth,opt.outHeight)/opt.inSampleSize > 2560) opt.inSampleSize *= 2
                        val b = requireNotNull(BitmapFactory.decodeFile(path,opt))
                        val upright = if (degrees == 0) b else Bitmap.createBitmap(b,0,0,b.width,b.height,Matrix().apply { postRotate(degrees.toFloat()) },true)
                        upright to size
                    }
                    main.execute {
                        busy = false; reset()
                        result.onSuccess { (bmp,size) -> review = bmp; photoSize = size; file = out }
                            .onFailure { hint = "照片预览失败，请重试" }
                    }
                }
            }
        })
    }
    fun retake() { if (!busy) { review = null; file = null; reset() } }
    fun export(uri: android.net.Uri) {
        val source = file ?: return
        busy = true
        io.execute {
            val result = runCatching { requireNotNull(host.contentResolver.openOutputStream(uri)).use { out -> source.inputStream().use { it.copyTo(out) } } }
            main.execute {
                busy = false
                android.widget.Toast.makeText(host,if (result.isSuccess) "已保存原图" else "保存失败，请重试",android.widget.Toast.LENGTH_SHORT).show()
                if (result.isSuccess) retake()
            }
        }
    }
    fun close() { generation++; handler.removeCallbacksAndMessages(null); provider?.unbindAll(); io.shutdown() }
}
