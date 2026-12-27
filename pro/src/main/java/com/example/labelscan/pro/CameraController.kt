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
    var enhance by mutableStateOf(prefs.getBoolean("enhance",false));private set
    var frames by mutableIntStateOf(prefs.getInt("frames",2).coerceIn(1,5));private set
    var interval by mutableIntStateOf(prefs.getInt("interval",150));private set
    fun changeEnhance(value:Boolean){enhance=value;prefs.edit().putBoolean("enhance",value).apply();engine.enhance=value;clearLive()}
    fun configure(n:Int,ms:Int){
        frames=n.coerceIn(1,5);interval=ms.coerceIn(100,300)
        prefs.edit().putInt("frames",frames).putInt("interval",interval).apply();clearLive()
    }
    private var afScanning = false
    private var waitAf = false
    private var afMiss = false
    private var force = false
    private val defaultHint = "点文字对焦 · 长按锁焦"

    private val engine=Recognition(host.applicationContext)
    private val templates=TemplateStore(host.applicationContext)
    var templateList by mutableStateOf(templates.all())
    var activeTemplate by mutableStateOf(templates.active())
    private val vote=Vote()
    var engineStatus by mutableStateOf("正在校验模型和字典…")
    var proof by mutableStateOf<Bitmap?>(null)
    var suggestion by mutableStateOf<Reading?>(null)
    init {
        engine.template=activeTemplate;engine.enhance=enhance
        io.execute {
            val status=runCatching {engine.diagnose()}.getOrElse {"加载失败：${it.message?:it.javaClass.simpleName}"}
            main.execute {engineStatus=status}
        }
    }
    fun reread(){
        val bmp=review?:return
        if(busy)return
        busy=true;suggestion=null
        io.execute {
            val r=runCatching {engine.photo(bmp)}.getOrNull()
            main.execute {
                busy=false;suggestion=r
                if(r==null)notifyUser("未能定位，保留原读数")
            }
        }
    }
    fun adopt(){
        val item=suggestion?:return
        model=item.model;serial=item.serial;proof=item.proof;choices=item.options;initial=item;suggestion=null
        note="已采用复读结果，请逐字确认"
    }
    fun exportProof(uri:android.net.Uri){
        val image=suggestion?.proof?:proof?:return
        busy=true
        io.execute {
            val ok=runCatching {requireNotNull(host.contentResolver.openOutputStream(uri)).use {check(image.compress(Bitmap.CompressFormat.PNG,100,it))}}.isSuccess
            main.execute {busy=false;notifyUser(if(ok)"已导出诊断图" else "导出失败")}
        }
    }
    private val records=host.getSharedPreferences("confirmed",0)
    var rows by mutableStateOf(currentRows())
    var history by mutableStateOf(false)
    var running by mutableStateOf(false)
    var live by mutableStateOf<Reading?>(null)
    var stable by mutableIntStateOf(0)
    var message by mutableStateOf("对准完整铭牌表格")
    var model by mutableStateOf("")
    var serial by mutableStateOf("")
    var note by mutableStateOf("")
    var detail by mutableStateOf<Bitmap?>(null)
    private var expected:Reading?=null
    private var blocked:String?=null
    private var missing=0
    private val pending=host.getSharedPreferences("pending",0)
    var waiting by mutableIntStateOf(pending.all.size)
    var reviewing by mutableStateOf("")
    private val queue=java.util.ArrayDeque<android.net.Uri>()
    private var batch=false
    private var total=0
    private var duplicates=0
    private var errors=0
    private var before=0
    private var queuedBefore=0
    private val gate=HoldGate()
    var hold by mutableIntStateOf(prefs.getInt("hold",400));private set
    var remaining by mutableIntStateOf(0);private set
    fun setHoldTime(ms:Int){hold=ms.coerceIn(0,800);prefs.edit().putInt("hold",hold).apply();clearLive()}
    var choices by mutableStateOf<List<List<String>>>(emptyList())
    private var lastNotice=0L
    private fun notifyUser(text:String){
        lastNotice=SystemClock.elapsedRealtime();hint=text
        android.widget.Toast.makeText(host,text,android.widget.Toast.LENGTH_SHORT).show()
    }
    fun selectTemplate(id:String) {
        val selected=templateList.firstOrNull { it.id==id } ?: return
        templates.select(id);activeTemplate=selected;engine.template=selected;blocked=null;running=false;clearLive()
        restoreZoom();notifyUser("已切换模板：${selected.name}")
    }
    fun saveTemplate(name:String,plate:NormRect,modelBox:NormRect,serialBox:NormRect,models:String,numbers:String,mode:Int,mp:String,sp:String,done:()->Unit) {
        val bmp=review?:return
        val clean=name.trim();val prior=activeTemplate
        val replace=prior.id!="default" && prior.name==clean
        if(clean.isBlank() || (!replace && templateList.any { it.name.equals(clean,true) })){notifyUser("请换一个未使用的名称");return}
        val id=if(replace) prior.id else java.util.UUID.randomUUID().toString()
        val sample=File(host.filesDir,"sample-$id.jpg")
        val saved=PlateTemplate(id,clean,plate,modelBox,serialBox,bmp.width.toFloat()/bmp.height,0,sample.path,models,numbers,mode,mp,sp)
        val currentZoom=desired
        busy=true;running=false
        io.execute {
            val result=runCatching {
                val s=minOf(1f,480f/maxOf(bmp.width,bmp.height))
                val thumb=Bitmap.createScaledBitmap(bmp,maxOf(1,(bmp.width*s).toInt()),maxOf(1,(bmp.height*s).toInt()),true)
                sample.outputStream().use {check(thumb.compress(Bitmap.CompressFormat.JPEG,85,it))}
                templates.save(saved);engine.template=saved
            }
            val read=if(result.isSuccess)runCatching {engine.photo(bmp)}.getOrNull() else null
            main.execute {
                busy=false
                if(result.isFailure)notifyUser("模板写入失败") else {
                    if(!replace)prefs.edit().putFloat("zoom:$id",currentZoom).apply()
                    templateList=templates.all();activeTemplate=saved;blocked=null;clearLive();initial=read;choices=read?.options.orEmpty();proof=read?.proof;suggestion=null
                    model=read?.model.orEmpty();serial=read?.serial.orEmpty();detail=read?.crop
                    note="已应用 $clean · 请核对新读数";done()
                }
            }
        }
    }
    private val prefix:String get()="@batch:"
    private fun currentRows()=records.all.filterKeys { !it.startsWith(prefix) }.values.filterIsInstance<String>().sortedDescending()
    private fun archives()=records.all.keys.filter {it.startsWith(prefix)}.sortedDescending()
    var batches by mutableStateOf(archives())
    var selectedBatch by mutableStateOf("")
    fun shownRows():List<String> {
        if(selectedBatch.isEmpty())return rows
        return records.getString(selectedBatch,null)?.lines().orEmpty()
    }
    fun finishBatch(archive:Boolean){
        if(busy || waiting>0 || selectedBatch.isNotEmpty() || rows.isEmpty())return
        val snapshot=rows;busy=true
        io.execute {
            val edit=records.edit()
            if(archive) edit.putString(prefix+java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS",java.util.Locale.CHINA).format(java.util.Date()),snapshot.joinToString("\n"))
            records.all.keys.filterNot {it.startsWith(prefix)}.forEach {edit.remove(it)}
            val ok=edit.commit()
            main.execute {busy=false;rows=currentRows();batches=archives();blocked=null;notifyUser(if(!ok)"写入失败，请检查存储" else if(archive)"已归档，开始新批次" else "已清空当前批次")}
        }
    }
    fun sheet(uri:android.net.Uri){
        val data=shownRows().reversed().map { it.split("  |  ") }
        io.execute {
            val ok=runCatching { requireNotNull(host.contentResolver.openOutputStream(uri)).use { XlsxWriter.write4(it,listOf("时间","型号","产品编号"),data) } }.isSuccess
            main.execute { notifyUser(if(ok) "已导出 ${data.size} 条" else "导出失败") }
        }
    }
    fun deleteRecord(row:String){
        if(busy || selectedBatch.isNotEmpty())return
        val serial=row.split("  |  ").getOrNull(2).orEmpty()
        busy=true
        io.execute {
            val ok=runCatching {
                val key=records.all.entries.firstOrNull {!it.key.startsWith(prefix) && it.value==row}?.key
                    ?: return@runCatching false
                records.edit().remove(key).commit()
            }.getOrDefault(false)
            main.execute {
                busy=false
                if(ok){if(blocked==serial)blocked=null;rows=currentRows();notifyUser("已删除记录 $serial")}
                else notifyUser("删除失败，请重试")
            }
        }
    }
    fun checkNext(){
        val key=pending.all.keys.minOrNull()?:return
        val paths=File(host.filesDir,key)
        val info=pending.getString(key,"").orEmpty().split("|")
        running=false;pauseScan(true);busy=true
        io.execute {
            val bmp=BitmapFactory.decodeFile(paths.path)
            val evidence=BitmapFactory.decodeFile(paths.path+".png")
            main.execute {
                choices=info.drop(3).map { it.split(",").filter(String::isNotBlank) }
                busy=false;proof=evidence;suggestion=null;reviewing=key;review=bmp?:Bitmap.createBitmap(10,10,Bitmap.Config.ARGB_8888)
                model=info.getOrNull(0).orEmpty();serial=info.getOrNull(1).orEmpty();photoSize="待核对 $waiting";note=info.getOrNull(2).orEmpty()
            }
        }
    }
    private fun removePending(){
        if(reviewing.isNotEmpty()){
            pending.edit().remove(reviewing).apply();File(host.filesDir,reviewing).delete();File(host.filesDir,"$reviewing.png").delete();reviewing="";waiting=pending.all.size
        }
    }
    fun skipPending(){removePending();retake();if(waiting>0)checkNext()}
    fun albums(list:List<android.net.Uri>){
        if(list.isEmpty()||busy)return
        running=false;queue.addAll(list);total=list.size;batch=total>1;duplicates=0;errors=0;before=rows.size;queuedBefore=waiting;nextPhoto()
    }
    private fun nextPhoto(){
        val uri=queue.pollFirst()
        if(uri!=null){album(uri);hint="批量识别 ${total-queue.size}/$total";return}
        batch=false;paused=false;busy=false
        notifyUser("新增 ${rows.size-before} · 重复 $duplicates · 待核 ${waiting-queuedBefore} · 失败 $errors")
    }
    private fun batchResult(bmp:Bitmap,r:Reading?,out:File,imported:Boolean){
        val prev=expected;val m=r?.model.orEmpty();val n=r?.serial.orEmpty()
        val match=imported || (prev!=null && prev.model==m && prev.serial==n && prev.score>=.90f)
        val autoSave=match && r!=null && r.verified && r.score>=.95f && Vote.valid(m,n)
        val reason=when{r==null->"未定位表格，请核对";!match->"预览 ${prev?.model} / ${prev?.serial} · 成片需核对";else->"请核对字符及首尾"}
        val key="pending-${java.util.UUID.randomUUID()}.jpg"
        busy=true
        io.execute {
            val outcome=runCatching {
                if(autoSave && records.contains(n)) "重复，已跳过"
                else if(autoSave){
                    val row=java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.CHINA).format(java.util.Date())+"  |  $m  |  $n"
                    check(records.edit().putString(n,row).commit());"已保存"
                }else{
                    File(host.filesDir,key).outputStream().use {check(bmp.compress(Bitmap.CompressFormat.JPEG,96,it))}
                    r?.proof?.let {sheet->File(host.filesDir,"$key.png").outputStream().use {check(sheet.compress(Bitmap.CompressFormat.PNG,100,it))}}
                    val picks=r?.options.orEmpty().joinToString("|"){list->list.filter {Rules.legal(it,false)}.joinToString(",")}
                    check(pending.edit().putString(key,"${m.replace("|","")}|${n.replace("|","")}|${reason.replace("|","")}|$picks").commit());"待核对"
                }
            }.getOrDefault("写入失败")
            main.execute {
                if(outcome=="已保存")rows=currentRows()
                if(outcome=="重复，已跳过")duplicates++
                if(outcome=="写入失败")errors++
                waiting=pending.all.size;blocked=prev?.serial;expected=null;busy=false;reset()
                if(imported)nextPhoto() else {
                    paused=false
                    if(outcome=="写入失败"){running=false;review=bmp;file=out;model=m;serial=n;note=outcome}
                    else {out.delete();if(outcome=="已保存")savedFeedback();notifyUser("$outcome $n · 请换下一块")}
                }
            }
        }
    }
    private var analysis:androidx.camera.core.ImageAnalysis?=null
    @Volatile private var seq=0
    @Volatile private var paused=false
    private var last=0L
    private fun clearLive(){ seq++;vote.reset();gate.reset();remaining=hold;stable=0;live=null;message="对准完整铭牌表格" }
    fun pauseScan(value:Boolean){paused=value;clearLive()}
    fun toggle(){running=!running;clearLive();blocked=null;hint=if(running)"连扫中 · 对准即可，无需按快门" else defaultHint}
    private fun analyze(image:androidx.camera.core.ImageProxy){
        val id=seq
        try {
            val now=SystemClock.elapsedRealtime()
            if(paused || now-last<interval) return
            last=now
            val crop=image.cropRect; val w=crop.width();val h=crop.height()
            val plane=image.planes[0];val buf=plane.buffer.duplicate();val start=buf.position()
            val pixels=ByteArray(w*h)
            for(y in 0 until h){
                val k=start+(crop.top+y)*plane.rowStride+crop.left*plane.pixelStride
                if(plane.pixelStride==1){buf.position(k);buf.get(pixels,y*w,w)}
                else for(x in 0 until w) pixels[y*w+x]=buf.get(k+x*plane.pixelStride)
            }
            val r=engine.frame(pixels,w,h,image.imageInfo.rotationDegrees)
            main.execute {
                if(id!=seq || paused || !ready || busy || history || review!=null || host.isDestroyed || !host.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@execute
                if(running && now-lastNotice>2400 && !policy.pending && !locked)hint="连扫中 · 对准即可，无需按快门"
                live=r
                if(r==null){missing++;if(missing>=3)blocked=null}else missing=0
                val eligible=r?.takeIf {it.tracked && it.clear && !policy.pending && !afScanning && !afMiss}
                val ok=vote.accept(eligible,now,frames)
                remaining=gate.remaining(if(vote.count>0)eligible else null,now,hold)
                stable=vote.count
                message=when {
                    r==null -> if(activeTemplate.id=="default")"请让表格四边完整入镜" else "对齐文字并检查样本格式"
                    blocked==r.serial -> "已处理，换下一块"
                    afScanning || afMiss -> "等待镜头合焦"
                    !r.tracked -> "未锁定外框，可手拍复核"
                    !activeTemplate.matches(r.model,false) || !activeTemplate.matches(r.serial,true) -> "检查首尾、前缀或手拍复核"
                    !r.clear -> "边缘不完整或模糊，请调整"
                    r.score<.9f || !Vote.valid(r.model,r.serial) -> "请靠近或手拍复核"
                    ok && remaining>0 -> "保持稳定 · 还需 $remaining ms"
                    ok -> "已通过 $frames 帧核验"
                    else -> "读数核验 $stable/$frames"
                }
                if(r!=null && running && ok && remaining==0 && blocked!=r.serial && !waitAf){
                    expected=r;capture()
                }
            }
        } catch(e:Throwable){main.execute { if(id==seq){clearLive();message="预览识别异常：${e.javaClass.simpleName}"} }}
        finally { image.close() }
    }
    fun album(uri:android.net.Uri){
        if(busy)return
        began=SystemClock.elapsedRealtime();paused=true;clearLive();busy=true;expected=null;hint="读取相册…"
        io.execute {
            val out=File(host.cacheDir,"import-${System.currentTimeMillis()}.img")
            runCatching { requireNotNull(host.contentResolver.openInputStream(uri)).use { input->out.outputStream().use { input.copyTo(it) } }; decode(out,true) }
                .onFailure {main.execute {busy=false;paused=false;errors++;if(batch)nextPhoto() else hint="读取照片失败"}}
        }
    }
    private var initial:Reading?=null
    private var began=0L
    var timing by mutableStateOf("")
    private val learning=host.getSharedPreferences("fieldCorrections",0)
    private fun savedFeedback(){
        view?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        runCatching {
            val tone=android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION,45)
            handler.postDelayed({tone.release()},250)
            tone.startTone(android.media.ToneGenerator.TONE_PROP_ACK,100)
        }
    }
    private fun learn(m:String,n:String){
        val old=initial?:return
        if(reviewing.isNotEmpty())return
        for(sn in listOf(false,true)){
            val changed=if(sn)old.serial!=n else old.model!=m
            val key="${activeTemplate.id}:$sn"
            learning.edit().putInt(key,(learning.getInt(key,0)+(if(changed)2 else -1)).coerceIn(0,8)).apply()
        }
    }
    fun confirm(){
        val m=model.trim();val n=serial.trim()
        if(!Vote.valid(m,n)){note="请核对两项，仅支持英文、数字及 . / _ -";return}
        if(records.contains(n)){note="此编号已保存，未重复写入";return}
        val row=java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.CHINA).format(java.util.Date())+"  |  $m  |  $n"
        busy=true
        io.execute {
            val saved=records.edit().putString(n,row).commit()
            main.execute {
                busy=false
                if(saved){learn(m,n);savedFeedback();rows=currentRows();blocked=expected?.serial?:n;val follow=reviewing.isNotEmpty();removePending();retake();if(follow&&waiting>0)checkNext();android.widget.Toast.makeText(host,"已保存 $n",android.widget.Toast.LENGTH_SHORT).show()}
                else note="保存失败，请检查存储空间"
            }
        }
    }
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
                val analyzer=androidx.camera.core.ImageAnalysis.Builder()
                    .setTargetResolution(android.util.Size(1280,960))
                    .setBackpressureStrategy(androidx.camera.core.ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis=analyzer;analyzer.setAnalyzer(io){ analyze(it) }
                val all=UseCaseGroup.Builder().setViewPort(requireNotNull(v.viewPort)).addUseCase(preview).addUseCase(cap).addUseCase(analyzer).build()
                val cam=try {p.bindToLifecycle(host,CameraSelector.DEFAULT_BACK_CAMERA,all)} catch(e:IllegalArgumentException){
                    analyzer.clearAnalyzer();analysis=null;p.unbindAll();message="本机仅支持拍照后识别"
                    p.bindToLifecycle(host,CameraSelector.DEFAULT_BACK_CAMERA,group)
                }
                camera = cam; shot = cap; hasFlash = cam.cameraInfo.hasFlashUnit()
                cam.cameraInfo.torchState.observe(host) { if (id == generation) flash = it == 1 }
                cam.cameraInfo.zoomState.observe(host) { if (id == generation) { zoom = it.zoomRatio; maximum = it.maxZoomRatio } }
                v.previewStreamState.observe(host) { state ->
                    if (generation == id) {
                        ready = state == PreviewView.StreamState.STREAMING
                        if (ready && !busy && review==null) {hint=defaultHint;restoreZoom()}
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
        clearLive(); ++focusEpoch; waitAf = false; force = false; policy.reset(); locked = false; point = null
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
    private var zoomToken=0
    private fun restoreZoom(){
        val token=++zoomToken
        val target=prefs.getFloat("zoom:${activeTemplate.id}",prefs.getFloat("zoom",1f))
        fun attempt(n:Int){
            if(token!=zoomToken || host.isDestroyed || review!=null || busy)return
            val cam=camera;val z=cam?.cameraInfo?.zoomState?.value
            if(ready && cam!=null && z!=null){
                desired=safeZoom(target,z.minZoomRatio,z.maxZoomRatio)
                if(kotlin.math.abs(desired-z.zoomRatio)<.03f)return
                if(n<3)cam.cameraControl.setZoomRatio(desired) else hint="倍率恢复失败，请手动调整"
            }
            if(n<3)handler.postDelayed({attempt(n+1)},400)
        }
        attempt(0)
    }
    fun changeZoom(value: Float) {
        val cam = camera ?: return; val z = cam.cameraInfo.zoomState.value ?: return
        if (busy || !ready || review != null) return
        if (locked || policy.pending || point != null || waitAf) reset()
        force = false
        clearLive()
        val target = safeZoom(value,z.minZoomRatio,z.maxZoomRatio); desired = target
        val token=++zoomToken
        prefs.edit().putFloat("zoom:${activeTemplate.id}",target).apply()
        val f = cam.cameraControl.setZoomRatio(target)
        f.addListener({ if (token==zoomToken) runCatching { f.get() }.onFailure { restoreZoom() } },main)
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
        paused=true;clearLive();busy = true; force = false; waitAf = false; hint = "正在拍摄识别…"
        val out = File(host.cacheDir,"sample-${System.currentTimeMillis()}.jpg")
        began=SystemClock.elapsedRealtime()
        cap.takePicture(ImageCapture.OutputFileOptions.Builder(out).build(),main,object: ImageCapture.OnImageSavedCallback {
            override fun onError(e: ImageCaptureException) { paused=false;expected=null;busy = false; hint = "拍摄失败：${e.message}" }
            override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                if (host.isDestroyed) return
                if (flash && !running) camera?.cameraControl?.enableTorch(false)
                io.execute { decode(out,false) }
            }
        })
    }
    private fun decode(out:File,imported:Boolean){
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
        val decoded=SystemClock.elapsedRealtime()
        val ocr=runCatching {
            val (bmp,size)=result.getOrThrow()
            engine.photo(bmp)
        }
        val end=SystemClock.elapsedRealtime()
        main.execute {
            if(host.isDestroyed)return@execute
            busy=false;reset()
            timing="出图 ${decoded-began} · 识别 ${end-decoded} · 总计 ${end-began} ms"
            result.onSuccess { (bmp,size) ->
                if(batch || expected!=null){batchResult(bmp,ocr.getOrNull(),out,imported);return@execute}
                val r=ocr.getOrNull();val prev=expected;initial=r;choices=r?.options.orEmpty();proof=r?.proof;suggestion=null
                detail=r?.crop;model=r?.model.orEmpty();serial=r?.serial.orEmpty()
                file=if(imported)null else out
                val reliable=!imported && r!=null && r.verified && r.score>=.95f && Vote.valid(model,serial) &&
                    activeTemplate.matches(model,false) && activeTemplate.matches(serial,true)
                if(reliable){saveQuick(model,serial,bmp,size);return@execute}
                review=bmp;photoSize=size
                note=when {
                    ocr.isFailure -> "识别异常：${ocr.exceptionOrNull()?.javaClass?.simpleName}，请手填"
                    r==null -> "未定位表格，请手填或重拍"
                    prev!=null && (prev.model!=model || prev.serial!=serial) -> "与预览不同：${prev.model} / ${prev.serial}，请核对"
                    !activeTemplate.matches(model,false) || !activeTemplate.matches(serial,true) -> "与样本规则不符，请人工核对"
                    !r.verified || r.score<.95f || !Vote.valid(model,serial) -> "读数不确定，请逐字核对"
                    prev!=null -> "预览与成片一致，请核对后保存"
                    else -> "请核对字母、连字符和前导零"
                }
            }.onFailure { paused=false;expected=null;errors++;if(batch)nextPhoto() else hint="照片解码失败" }
        }
        if(imported)out.delete()
    }
    private fun saveQuick(m:String,n:String,bmp:Bitmap,size:String){
        val row=java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.CHINA).format(java.util.Date())+"  |  $m  |  $n"
        busy=true
        io.execute {
            val duplicate=records.contains(n)
            val saved=!duplicate && records.edit().putString(n,row).commit()
            main.execute {
                busy=false
                when {
                    duplicate -> {blocked=n;retake();notifyUser("编号 $n 已保存，未重复写入")}
                    saved -> {learn(m,n);rows=currentRows();blocked=n;savedFeedback();retake();notifyUser("已保存 $n")}
                    else -> {review=bmp;photoSize=size;note="保存失败，请检查存储空间"}
                }
            }
        }
    }
    fun retake() { if (!busy) { reviewing="";review = null; detail=null; file?.delete(); file = null;expected=null;initial=null;choices=emptyList();proof=null;suggestion=null;timing="";reset();paused=false;restoreZoom() } }
    fun export(uri: android.net.Uri) {
        val source = file ?: return
        busy = true
        io.execute {
            val result = runCatching { requireNotNull(host.contentResolver.openOutputStream(uri)).use { out -> source.inputStream().use { it.copyTo(out) } } }
            main.execute {
                busy = false
                android.widget.Toast.makeText(host,if (result.isSuccess) "已保存原图" else "保存失败，请重试",android.widget.Toast.LENGTH_SHORT).show()

            }
        }
    }
    fun close() { generation++; handler.removeCallbacksAndMessages(null); paused=true;seq++;analysis?.clearAnalyzer();provider?.unbindAll();io.execute {engine.close()}; io.shutdown() }
}
