package com.example.labelscan.pro

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.util.Locale

private val ink = Color(0xff0c151d)
private val mint = Color(0xff5de6c3)
private val dim = Color(0xffb0bdc8)
private val panel = Color(0xff1c2b37)
private fun ratio(f: Float) = String.format(Locale.US,"%.1f×",f)

class MainActivity : ComponentActivity() {
    private lateinit var camera: CameraController
    private var granted by mutableStateOf(false)
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    private val save = registerForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri -> uri?.let { camera.export(it) } }
    private val pick=registerForActivityResult(ActivityResultContracts.GetMultipleContents()){ camera.albums(it) }
    private val sheet=registerForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")){uri->uri?.let(camera::sheet)}
    private fun allowed() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        camera = CameraController(this); granted = allowed()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary=mint,background=ink,surface=panel)) {
                Surface(Modifier.fillMaxSize(), color=ink,contentColor=Color.White) {
                    if (granted) Scanner(camera,{pick.launch("image/*")},{sheet.launch("铭牌记录.xlsx")}) { save.launch("铭牌_${System.currentTimeMillis()}.jpg") }
                    else Column(Modifier.padding(24.dp),verticalArrangement=Arrangement.Center) {
                        Text("铭牌扫描 Pro",fontSize=24.sp)
                        Text("需要相机权限才能取景。照片只在本机处理。",Modifier.padding(vertical=20.dp))
                        Button(onClick={permission.launch(Manifest.permission.CAMERA)}) { Text("允许使用相机") }
                        TextButton(onClick={startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:$packageName")))}) { Text("打开应用设置") }
                    }
                }
            }
        }
        if (!granted && state == null) permission.launch(Manifest.permission.CAMERA)
    }
    override fun onResume() { super.onResume(); granted = allowed() }
    override fun onPause() { camera.reset(); super.onPause() }
    override fun onDestroy() { camera.close(); super.onDestroy() }
}

@Composable private fun Scanner(c: CameraController, pick:()->Unit, exportSheet:()->Unit, save: () -> Unit) {
    Box(Modifier.fillMaxSize().background(ink)) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically) {
                Text("批扫",fontSize=17.sp)
                Spacer(Modifier.weight(1f))
                TextButton(onClick=c::checkNext,enabled=c.waiting>0 && !c.busy) { Text("待核 ${c.waiting}") }
                TextButton(onClick={c.history=true;c.pauseScan(true)},enabled=!c.busy) { Text("记录 ${c.rows.size}") }
                TextButton(onClick={c.diagnostics = !c.diagnostics}) { Text(if(c.diagnostics) "收起" else "诊断") }
                TextButton(onClick=c::light,enabled=c.ready && c.hasFlash && !c.busy) { Text(if(c.flash) "关补光" else "补光") }
            }
            Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black)) {
                AndroidView(factory={ctx -> PreviewView(ctx).also(c::attach)},modifier=Modifier.fillMaxSize().clipToBounds())
                Guides(c)
                Column(Modifier.align(Alignment.TopCenter).padding(top=12.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(c.hint,Modifier.background(ink.copy(alpha=.86f),RoundedCornerShape(12.dp)).padding(horizontal=14.dp,vertical=8.dp),fontSize=13.sp)
                    if (c.failed) Button(onClick=c::bind) { Text("重试") }
                    if (c.diagnostics) Text("${android.os.Build.MODEL}  /  Android ${android.os.Build.VERSION.RELEASE}\n${c.af}  ·  ${ratio(c.zoom)}  ·  上限 ${ratio(c.maximum)}\n离线 OCR · ${c.message}",Modifier.padding(6.dp).background(ink.copy(alpha=.9f)).padding(10.dp),color=mint,fontSize=12.sp)
                }
                Row(Modifier.align(Alignment.BottomCenter).padding(bottom=12.dp).background(ink.copy(alpha=.88f),CircleShape).padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically) {
                    listOf(1f,1.5f,2f,3f).filter { it <= c.maximum }.forEach { n ->
                        val selected = kotlin.math.abs(n-c.zoom)<.05f
                        Box(Modifier.size(49.dp).clip(CircleShape).background(if(selected) mint else Color.Transparent).clickable(enabled=c.ready && !c.busy){ c.changeZoom(n) },contentAlignment=Alignment.Center) {
                            Text(ratio(n),color=if(selected) ink else Color.White,fontSize=13.sp)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(38.dp).padding(horizontal=20.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(if(c.locked) "已手动锁焦" else c.af,color=if(c.locked) mint else dim,fontSize=13.sp)
                Spacer(Modifier.weight(1f)); Text(ratio(c.zoom),color=mint,fontSize=14.sp)
            }
            Column(Modifier.fillMaxWidth().background(ink).height(50.dp).padding(horizontal=20.dp)) {
                Text("型号    ${c.live?.model?:"—"}",fontSize=15.sp,maxLines=1)
                Text("编号    ${c.live?.serial?:"—"}",fontSize=15.sp,maxLines=1,color=mint)
            }
            Row(Modifier.fillMaxWidth().height(90.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceEvenly) {
                TextButton(onClick=pick,enabled=!c.busy,modifier=Modifier.width(92.dp)) { Text("相册多选") }
                Box(Modifier.size(78.dp).clip(CircleShape).border(3.dp,mint,CircleShape).padding(7.dp).background(if(c.ready && !c.busy) Color.White else panel,CircleShape).semantics { contentDescription="拍照" }.clickable(enabled=c.ready && !c.busy,onClick=c::shutter),contentAlignment=Alignment.Center) { if(c.busy) CircularProgressIndicator(Modifier.size(26.dp)) }
                TextButton(onClick=c::reset,enabled=c.ready && !c.busy,modifier=Modifier.width(92.dp)) { Text(if(c.locked) "解锁" else "自动对焦") }
            }
            Row(Modifier.fillMaxWidth().height(54.dp).padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically){
                Text(c.message,Modifier.weight(1f),fontSize=13.sp,color=mint)
                Button(onClick=c::toggle,enabled=!c.busy && c.ready){ Text(if(c.running) "停止连扫" else "开始连扫") }
            }
        }
        if(c.history){
            fun closeRecords(){c.history=false;c.pauseScan(false)}
            AlertDialog(onDismissRequest={closeRecords()},title={Text("本机记录 · ${c.rows.size}")},text={
                Column(Modifier.verticalScroll(rememberScrollState())){
                    if(c.rows.isEmpty())Text("还没有确认的记录")
                    c.rows.forEach {Text(it.replace("  |  ","\n"),Modifier.padding(vertical=8.dp));HorizontalDivider()}
                }
            },dismissButton={TextButton(onClick=exportSheet,enabled=c.rows.isNotEmpty()){Text("导出 Excel")}},confirmButton={TextButton(onClick={closeRecords()}){Text("返回")}})
        }
        c.review?.let { bmp ->
            BackHandler { c.retake() }
            Column(Modifier.fillMaxSize().background(ink).imePadding().clickable(enabled=false){},horizontalAlignment=Alignment.CenterHorizontally) {
                var full by remember(bmp){mutableStateOf(false)}
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("核对 · ${c.photoSize}",fontSize=14.sp)
                    if(c.detail!=null)TextButton(onClick={full=!full}){Text(if(full)"看铭牌" else "看全图")}
                    if(c.file!=null)TextButton(onClick=save,enabled=!c.busy){Text("存原图")}
                }
                var scale by remember(bmp) { mutableFloatStateOf(1f) }
                var offset by remember(bmp) { mutableStateOf(Offset.Zero) }
                Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().pointerInput(bmp) {
                    detectTransformGestures { _,pan,z,_ ->
                        scale=(scale*z).coerceIn(1f,6f)
                        val maxX=size.width*(scale-1)/2; val maxY=size.height*(scale-1)/2
                        offset=Offset((offset.x+pan.x).coerceIn(-maxX,maxX),(offset.y+pan.y).coerceIn(-maxY,maxY))
                    }
                }) {
                    Image((if(full) bmp else c.detail?:bmp).asImageBitmap(),"拍摄结果",Modifier.fillMaxSize().graphicsLayer { scaleX=scale; scaleY=scale; translationX=offset.x; translationY=offset.y })
                }
                Column(Modifier.fillMaxWidth().heightIn(max=272.dp).verticalScroll(rememberScrollState()).padding(horizontal=16.dp)){
                    Text(c.note,color=Color(0xffffcf79),fontSize=13.sp)
                    OutlinedTextField(c.model,{c.model=it.uppercase()},Modifier.fillMaxWidth(),label={Text("型号")},singleLine=true,enabled=!c.busy)
                    OutlinedTextField(c.serial,{c.serial=it.uppercase()},Modifier.fillMaxWidth(),label={Text("产品编号")},singleLine=true,enabled=!c.busy)
                    Row(Modifier.fillMaxWidth().padding(vertical=12.dp),horizontalArrangement=Arrangement.SpaceEvenly) {
                        if(c.reviewing.isNotEmpty()){
                            var ask by remember {mutableStateOf(false)}
                            OutlinedButton(onClick={ask=true},enabled=!c.busy){Text("丢弃此条")}
                            if(ask)AlertDialog(onDismissRequest={ask=false},title={Text("丢弃当前待核照片？")},text={Text("仅移除本应用的待核副本，不影响相册原图。")},confirmButton={TextButton(onClick={ask=false;c.skipPending()}){Text("丢弃")}},dismissButton={TextButton(onClick={ask=false}){Text("取消")}})
                        }else OutlinedButton(onClick=c::retake,enabled=!c.busy){Text("重拍 / 返回")}
                        Button(onClick=c::confirm,enabled=!c.busy){Text("确认保存")}
                    }
                }
            }
        }
    }
}

@Composable private fun Guides(c: CameraController) {
    Canvas(Modifier.fillMaxSize()) {
        val w = minOf(size.width*.86f,size.height*1.15f); val h = w*.514f
        val x = (size.width-w)/2; val y = (size.height-h)/2
        val stroke = 2.dp.toPx()
        val lines=c.live?.lines
        if(lines!=null){
            for(k in 0..2) for(i in 0..3){
                fun pt(j:Int):Offset {val a=k*8+2*(j%4);return Offset(lines[a]*size.width,lines[a+1]*size.height)}
                drawLine(if(c.stable==3) mint else if(k==0) Color(0xff65b8ff) else Color(0xffffcb68),pt(i),pt(i+1),if(k==0) stroke else stroke*.65f)
            }
        } else for (sx in listOf(1,-1)) for (sy in listOf(1,-1)) {
            val p=Offset(if(sx==1)x else x+w,if(sy==1)y else y+h)
            drawLine(mint,p,p+Offset(sx*w*.08f,0f),stroke)
            drawLine(mint,p,p+Offset(0f,sy*w*.08f),stroke)
        }
        c.point?.let { drawCircle(if(c.locked) mint else Color(0xffffcb68),28.dp.toPx(),Offset(it.x*size.width,it.y*size.height),style=Stroke(stroke)) }
    }
}
