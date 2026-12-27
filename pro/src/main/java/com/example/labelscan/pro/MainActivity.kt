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
import androidx.compose.foundation.gestures.detectDragGestures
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
    private val proofSave=registerForActivityResult(ActivityResultContracts.CreateDocument("image/png")){it?.let(camera::exportProof)}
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
                    if (granted) Scanner(camera,{proofSave.launch("OCR_${System.currentTimeMillis()}.png")},{pick.launch("image/*")},{sheet.launch("铭牌记录.xlsx")}) { save.launch("铭牌_${System.currentTimeMillis()}.jpg") }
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

@Composable private fun Scanner(c: CameraController, exportProof:()->Unit, pick:()->Unit, exportSheet:()->Unit, save: () -> Unit) {
    var templateDialog by remember {mutableStateOf(false)}
    Box(Modifier.fillMaxSize().background(ink)) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick={templateDialog=true;c.pauseScan(true)},enabled=!c.busy){Text("模板",fontSize=14.sp)}
                Spacer(Modifier.weight(1f))
                TextButton(onClick=c::checkNext,enabled=c.waiting>0 && !c.busy) { Text("待核 ${c.waiting}") }
                TextButton(onClick={c.history=true;c.pauseScan(true)},enabled=!c.busy) { Text("记录 ${c.rows.size}") }
                TextButton(onClick={c.running=false;c.reset();c.pauseScan(true);c.diagnostics=true},enabled=!c.busy) { Text("设置") }
                TextButton(onClick=c::light,enabled=c.ready && c.hasFlash && !c.busy) { Text(if(c.flash) "关补光" else "补光") }
            }
            Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black)) {
                AndroidView(factory={ctx -> PreviewView(ctx).also(c::attach)},modifier=Modifier.fillMaxSize().clipToBounds())
                Guides(c)
                Column(Modifier.align(Alignment.TopCenter).padding(top=12.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(c.hint,Modifier.background(ink.copy(alpha=.86f),RoundedCornerShape(12.dp)).padding(horizontal=14.dp,vertical=8.dp),fontSize=13.sp)
                    Text("模板：${c.activeTemplate.name}",Modifier.padding(top=4.dp),color=mint,fontSize=12.sp)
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
        if(c.diagnostics){
            fun finish(){c.diagnostics=false;c.pauseScan(false)}
            AlertDialog(onDismissRequest={finish()},title={Text("连扫设置与诊断")},text={
                Column(Modifier.verticalScroll(rememberScrollState())){
                    Text("连续一致 ${c.frames} 帧 · 默认 1 帧（快速）")
                    Row {for(i in 1..5) Box(Modifier.weight(1f).height(48.dp).background(if(i==c.frames)mint else panel).clickable {c.configure(i,c.interval)},contentAlignment=Alignment.Center){Text("$i",color=if(i==c.frames)ink else Color.White)}}
                    Text("最短间隔（毫秒）",Modifier.padding(top=12.dp))
                    Row {for(i in listOf(100,150,200,240,300))Box(Modifier.weight(1f).height(48.dp).background(if(i==c.interval)mint else panel).clickable {c.configure(c.frames,i)},contentAlignment=Alignment.Center){Text("$i",color=if(i==c.interval)ink else Color.White,fontSize=13.sp)}}
                    Text("稳定时间（毫秒）",Modifier.padding(top=12.dp))
                    Row {for(i in listOf(0,200,400,600,800))Box(Modifier.weight(1f).height(48.dp).background(if(i==c.hold)mint else panel).clickable {c.setHoldTime(i)},contentAlignment=Alignment.Center){Text(if(i==0)"立即" else "$i",color=if(i==c.hold)ink else Color.White,fontSize=13.sp)}}
                    Text("默认 1 帧 + 立即触发；成片仍做全框/保护框复核，异常才转待核。担心误拍可调回 2 帧、200～400ms。",fontSize=13.sp)
                    Row(Modifier.fillMaxWidth().padding(top=12.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)) {
                            Text("增强识别（低光辅助）",fontSize=14.sp)
                            Text(if(c.enhance)"已开启 · 高对比或反光时可能降低准确率" else "已关闭 · 全框 + 保护框复核，异常才扩边不裁",fontSize=12.sp,color=dim)
                        }
                        Switch(checked=c.enhance,onCheckedChange={c.changeEnhance(it)},enabled=!c.busy)
                    }
                    HorizontalDivider(Modifier.padding(vertical=12.dp))
                    Text(c.engineStatus,color=mint)
                    Text("${android.os.Build.MODEL} · ${c.af} · ${ratio(c.zoom)}")
                }
            },confirmButton={TextButton(onClick={finish()}){Text("完成")}})
        }
        if(templateDialog){
            AlertDialog(onDismissRequest={templateDialog=false;c.pauseScan(false)},title={Text("选择铭牌模板")},text={
                Column(Modifier.verticalScroll(rememberScrollState())){
                    c.templateList.forEach { t ->
                        Row(Modifier.fillMaxWidth().clickable { c.selectTemplate(t.id);templateDialog=false;c.pauseScan(false) },verticalAlignment=Alignment.CenterVertically){
                            RadioButton(selected=t.id==c.activeTemplate.id,onClick={c.selectTemplate(t.id);templateDialog=false;c.pauseScan(false)})
                            remember(t){if(t.sample.isBlank())null else android.graphics.BitmapFactory.decodeFile(t.sample)}?.let { Image(it.asImageBitmap(),null,Modifier.size(48.dp)) }
                            Text(t.name,Modifier.weight(1f));Text(if(t.id==c.activeTemplate.id)"当前" else "",fontSize=12.sp,color=mint)
                        }
                    }
                    HorizontalDivider();Text("校正：先拍一张清晰铭牌，在核对页点“校正模板”。",Modifier.padding(top=12.dp),fontSize=13.sp,color=dim)
                }
            },confirmButton={TextButton(onClick={templateDialog=false;c.pauseScan(false)}){Text("返回")}})
        }
        if(c.history){
            fun closeRecords(){if(!c.busy){c.history=false;c.selectedBatch="";c.pauseScan(false)}}
            var action by remember { mutableStateOf("") }
            var deleting by remember { mutableStateOf<String?>(null) }
            var menu by remember { mutableStateOf(false) }
            val data=c.shownRows();val current=c.selectedBatch.isEmpty()
            AlertDialog(onDismissRequest={closeRecords()},title={Text("本机记录 · ${data.size}")},text={
                Column {
                    Box {
                        TextButton(onClick={menu=true}){Text(if(current)"当前批次 · 切换历史" else c.selectedBatch.substringAfter(":"))}
                        DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                            (listOf("")+c.batches).forEach { key->DropdownMenuItem(text={Text(if(key.isEmpty())"当前批次" else key.substringAfter(":"))},onClick={c.selectedBatch=key;menu=false}) }
                        }
                    }
                    if(current){
                        if(c.waiting>0)Text("请先处理 ${c.waiting} 条待核照片")
                        Row { listOf("新建批次","清空本批").forEach { a->TextButton(enabled=!c.busy && data.isNotEmpty() && c.waiting==0,onClick={action=a}){Text(a)} } }
                    }
                    Text("导出后保留记录",fontSize=12.sp,color=dim)
                    if(data.isEmpty())Text("暂无记录")
                    androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=320.dp)) {
                        items(data.size){i->
                            val line=data[i]
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                Text(line.replace("  |  ","\n"),Modifier.weight(1f).padding(vertical=8.dp))
                                if(current)TextButton(onClick={deleting=line},enabled=!c.busy){Text("删除",color=Color(0xffff8a80))}
                            }
                            HorizontalDivider()
                        }
                    }
                }
            },dismissButton={TextButton(onClick=exportSheet,enabled=!c.busy && data.isNotEmpty()){Text("导出 Excel")}},confirmButton={TextButton(onClick={closeRecords()}){Text("返回")}})
            deleting?.let {line->
                AlertDialog(onDismissRequest={if(!c.busy)deleting=null},title={Text("删除单条记录？")},text={Text(line.replace("  |  ","\n"))},confirmButton={TextButton(onClick={deleting=null;c.deleteRecord(line)},enabled=!c.busy){Text("删除")}},dismissButton={TextButton(onClick={deleting=null},enabled=!c.busy){Text("取消")}})
            }
            if(action.isNotEmpty()){
                val archive=action=="新建批次"
                AlertDialog(onDismissRequest={action=""},title={Text("$action？")},text={Text(if(archive)"归档 ${data.size} 条记录，历史可查。新批次从零开始。" else "永久删除本批 ${data.size} 条记录，无法恢复。历史不受影响。建议先导出。")},confirmButton={TextButton(onClick={action="";c.finishBatch(archive)}){Text(if(archive)"归档并新建" else "确认永久清空")}},dismissButton={TextButton(onClick={action=""}){Text("取消")}})
            }
        }
        c.review?.let { bmp ->
            BackHandler { c.retake() }
            Column(Modifier.fillMaxSize().background(ink).imePadding().clickable(enabled=false){},horizontalAlignment=Alignment.CenterHorizontally) {
                var full by remember(bmp,c.activeTemplate.id){mutableStateOf(false)}
                var editing by remember(bmp){mutableStateOf(false)}
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("核对",fontSize=14.sp)
                    if(c.detail!=null)TextButton(onClick={full=!full}){Text(if(full)"看铭牌" else "看全图")}
                    if(c.file!=null)TextButton(onClick=save,enabled=!c.busy){Text("存原图")}
                    if(c.reviewing.isEmpty())TextButton(onClick={editing=true},enabled=!c.busy){Text("校正模板")}
                }
                if(editing) TemplateEditor(c,bmp){editing=false}
                var inspect by remember(bmp){mutableStateOf(false)}
                if(inspect)androidx.compose.ui.window.Dialog(onDismissRequest={if(!c.busy)inspect=false},properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){
                    Column(Modifier.fillMaxSize().background(ink).padding(14.dp)){
                        Text("成片 OCR 输入 · 灰度图",fontSize=20.sp)
                        Text(c.engineStatus,color=mint,fontSize=13.sp)
                        Text("复读使用当前模板：${c.activeTemplate.name} · 双指缩放",fontSize=13.sp)
                        val img=c.suggestion?.proof?:c.proof
                        var z by remember(img){mutableFloatStateOf(1f)}
                        var pan by remember(img){mutableStateOf(Offset.Zero)}
                        Box(Modifier.fillMaxWidth().weight(1f).clipToBounds().pointerInput(img){detectTransformGestures {_,d,f,_->
                            z=(z*f).coerceIn(1f,6f);val dx=size.width*(z-1)/2;val dy=size.height*(z-1)/2
                            pan=Offset((pan.x+d.x).coerceIn(-dx,dx),(pan.y+d.y).coerceIn(-dy,dy))
                        }},contentAlignment=Alignment.Center){
                            if(img!=null)Image(img.asImageBitmap(),"字段、分数与耗时",Modifier.fillMaxSize().graphicsLayer {scaleX=z;scaleY=z;translationX=pan.x;translationY=pan.y}) else Text("暂无字段输入，请检查定位")
                        }
                        c.suggestion?.let {r->Text("复读建议：${r.model} / ${r.serial}",color=mint);Button(onClick={c.adopt();inspect=false},enabled=!c.busy){Text("采用建议并返回核对")}}
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly){
                            TextButton(onClick={inspect=false;c.suggestion=null},enabled=!c.busy){Text("返回")}
                            TextButton(onClick=exportProof,enabled=img!=null && !c.busy){Text("存诊断图")}
                            Button(onClick=c::reread,enabled=!c.busy){Text(if(c.busy)"处理中" else "重新识别")}
                        }
                    }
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
                    if(c.timing.isNotEmpty() && c.reviewing.isEmpty())Text(c.timing,color=mint,fontSize=12.sp)
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text(c.note,Modifier.weight(1f),color=Color(0xffffcf79),fontSize=13.sp)
                        TextButton(onClick={c.suggestion=null;inspect=true},enabled=!c.busy){Text("OCR 诊断")}
                    }
                    OutlinedTextField(c.model,{c.model=it.uppercase()},Modifier.fillMaxWidth(),label={Text("型号")},singleLine=true,enabled=!c.busy)
                    OutlinedTextField(c.serial,{c.serial=it.uppercase()},Modifier.fillMaxWidth(),label={Text("产品编号")},singleLine=true,enabled=!c.busy)
                    c.choices.forEachIndexed { i,items->if(items.size>1){
                        Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically){
                            Text(if(i==0)"型号候选" else "编号候选",fontSize=12.sp)
                            items.forEach {value->TextButton(enabled=!c.busy,onClick={if(i==0)c.model=value else c.serial=value}){Text(value,color=if(value==(if(i==0)c.model else c.serial))mint else Color.White)}}
                        }
                    }}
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

@Composable private fun TemplateEditor(c:CameraController,bmp:android.graphics.Bitmap,close:()->Unit){
    val t=c.activeTemplate
    val ratio=bmp.width.toFloat()/bmp.height
    var models by remember {mutableStateOf(t.models)}
    var numbers by remember {mutableStateOf(t.numbers)}
    var mode by remember {mutableIntStateOf(t.mode)}
    var rules by remember {mutableStateOf(false)}
    var mp by remember {mutableStateOf(t.modelPrefix)}
    var sp by remember {mutableStateOf(t.serialPrefix)}
    val compatible=listOf(mp to models,sp to numbers).all { (prefix,raw)->prefix.matches(Regex("[A-Z0-9._/-]{0,64}")) && Rules.examples(raw).all {it.startsWith(prefix)} }
    val legal=compatible && Rules.examples(models).all {Rules.legal(it,false)} && Rules.examples(numbers).all {Rules.legal(it,true)}
    var name by remember {mutableStateOf(if(t.id=="default")"" else t.name)}
    var big by remember {mutableStateOf(if(t.id=="default")NormRect(.08f,.35f,.84f,.3f) else t.boxes(ratio).first())}
    var model by remember {mutableStateOf(t.model)}
    var serial by remember {mutableStateOf(t.serial)}
    var active by remember {mutableIntStateOf(0)}
    androidx.compose.ui.window.Dialog(onDismissRequest={if(!c.busy)close()},properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)) {
        Column(Modifier.fillMaxSize().background(ink).padding(12.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            OutlinedTextField(name,{name=it},label={Text("模板名称")},singleLine=true)
            TextButton(onClick={rules=true}){Text(if(models.isBlank() && numbers.isBlank())"填写型号和编号样本 · 自动分析" else "样本规则 · ${listOf("严格","智能","宽松")[mode]}")}
            if(rules)AlertDialog(onDismissRequest={rules=false},title={Text("样本自动分析")},text={
                Column(Modifier.verticalScroll(rememberScrollState())){
                    Text("可填多个，用逗号或换行分隔。A 表示字母，9 表示数字。留空使用通用规则。",fontSize=13.sp)
                    OutlinedTextField(models,{models=it.uppercase().take(512)},label={Text("型号样本")},maxLines=3)
                    Text(Rules.summary(models),color=mint)
                    OutlinedTextField(numbers,{numbers=it.uppercase().take(512)},label={Text("产品编号样本")},maxLines=3)
                    Text(Rules.summary(numbers),color=mint)
                    OutlinedTextField(mp,{mp=it.trim().uppercase()},label={Text("型号固定前缀，如 DYC-JQ")},singleLine=true)
                    OutlinedTextField(sp,{sp=it.trim().uppercase()},label={Text("编号固定前缀，如 C")},singleLine=true)
                    Text(if(compatible)"前缀可留空。仅用于校验，不替换原字。" else "前缀不合法或与样本不符",color=if(compatible)dim else Color.Yellow)
                    Row{listOf("严格","智能","宽松").forEachIndexed { i,s->TextButton(onClick={mode=i}){Text(if(i==mode)"●$s" else s)} }}
                    Text(listOf("匹配样本格式及共有字母前缀","匹配字符结构，同结构的尾数长度可在样本范围内变化","允许样本长度上下浮动一位，仍需复读")[mode],fontSize=13.sp)
                    if(!legal)Text("型号至少3位，编号至少5位并含数字。仅支持字母、数字和 . / _ -",color=Color.Yellow)
                }
            },confirmButton={TextButton(onClick={rules=false},enabled=legal){Text("完成")}})
            Text("大框贴合表格四边，两个小框留足首尾。拖动移位，滑条调大小。",fontSize=12.sp,color=dim)
            Row{listOf("铭牌","型号","编号").forEachIndexed { i,s -> TextButton(onClick={active=i}){Text(if(i==active)"● $s" else s)} }}
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
            Box(Modifier.aspectRatio(ratio).background(Color.Black)){
                Image(bmp.asImageBitmap(),"校正底图",Modifier.fillMaxSize())
                Canvas(Modifier.fillMaxSize().pointerInput(active){
                    detectDragGestures { change,delta ->
                        change.consume()
                        fun move(r:NormRect)=r.copy(x=r.x+delta.x/size.width/(if(active==0)1f else big.w),y=r.y+delta.y/size.height/(if(active==0)1f else big.h)).clamp()
                        when(active){0->big=move(big);1->model=move(model);else->serial=move(serial)}
                    }
                }){
                    listOf(big,big.inside(model),big.inside(serial)).forEachIndexed { i,r ->
                        val color=if(i==active)Color.Yellow else if(i==0)Color.Cyan else mint
                        drawRect(color,Offset(r.x*size.width,r.y*size.height),Size(r.w*size.width,r.h*size.height),style=Stroke(if(i==active)3.dp.toPx() else 1.dp.toPx()))
                    }
                }
            }
            }
            val selected=when(active){0->big;1->model;else->serial}
            fun update(r:NormRect){when(active){0->big=r;1->model=r;else->serial=r}}
            Text("宽度 ${(selected.w*100).toInt()}%",fontSize=12.sp)
            Slider(value=selected.w,onValueChange={update(selected.copy(w=it).clamp())},valueRange=.05f..1f)
            Text("高度 ${(selected.h*100).toInt()}%",fontSize=12.sp)
            Slider(value=selected.h,onValueChange={update(selected.copy(h=it).clamp())},valueRange=.04f..1f)
            Row {
                TextButton(onClick=close,enabled=!c.busy){Text("取消")}
                Button(onClick={c.saveTemplate(name,big,model,serial,models,numbers,mode,mp,sp,close)},enabled=!c.busy && name.isNotBlank() && legal){Text(if(name.trim()==t.name)"更新模板" else "另存并应用")}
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
                drawLine(if(c.stable==c.frames && c.remaining==0) mint else if(k==0) Color(0xff65b8ff) else Color(0xffffcb68),pt(i),pt(i+1),if(k==0) stroke else stroke*.65f)
            }
        } else if(c.activeTemplate.id!="default") {
            c.activeTemplate.boxes(size.width/size.height).forEachIndexed { i,r->
                drawRect(if(i==0)Color.Cyan else Color.Yellow,Offset(r.x*size.width,r.y*size.height),Size(r.w*size.width,r.h*size.height),style=Stroke(stroke))
            }
        } else for (sx in listOf(1,-1)) for (sy in listOf(1,-1)) {
            val p=Offset(if(sx==1)x else x+w,if(sy==1)y else y+h)
            drawLine(mint,p,p+Offset(sx*w*.08f,0f),stroke)
            drawLine(mint,p,p+Offset(0f,sy*w*.08f),stroke)
        }
        c.point?.let { drawCircle(if(c.locked) mint else Color(0xffffcb68),28.dp.toPx(),Offset(it.x*size.width,it.y*size.height),style=Stroke(stroke)) }
    }
}
