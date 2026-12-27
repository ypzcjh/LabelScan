package com.example.labelscan.pro

import android.content.Context
import android.graphics.Bitmap
import ai.onnxruntime.*
import java.nio.FloatBuffer
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.*
import org.opencv.imgproc.Imgproc as CV
import kotlin.math.*

data class Reading(val model:String,val serial:String,val score:Float,val lines:FloatArray,val crop:Bitmap?=null,val verified:Boolean=false,val proof:Bitmap?=null,
    val options:List<List<String>> = emptyList(),val clear:Boolean=true,val tracked:Boolean=true)

private class Memory:AutoCloseable {
    val mats=ArrayList<Mat>()
    fun <T:Mat> keep(m:T):T { mats.add(m); return m }
    fun mat()=keep(Mat())
    override fun close() { mats.asReversed().forEach { it.release() } }
}

// All calls, including close, run on a single worker.
class Recognition(private val ctx:Context):AutoCloseable {
    @Volatile var template:PlateTemplate = PlateTemplate.defaults()
    @Volatile var enhance:Boolean = false

    private val env by lazy { OrtEnvironment.getEnvironment() }
    private fun asset(name:String,hash:String):ByteArray {
        val data=ctx.assets.open(name).use {it.readBytes()}
        val actual=java.security.MessageDigest.getInstance("SHA-256").digest(data).joinToString(""){"%02x".format(it.toInt() and 255)}
        check(actual==hash){"$name 校验失败"};return data
    }
    private val keys by lazy { listOf("")+asset("keys.txt","28b2362ad4ab2dc38769aa72feb535e3a9ddb3fd2a7585a05920e6393b1dc7f7").inputStream().bufferedReader().use { it.readLines() }+listOf(" ") }
    fun diagnose():String {
        check(loaded);val n=keys.size-2;session.value
        return "PP-OCRv4 · CPU · 已加载\n模型与字典校验通过 · $n 项"
    }
    private val session = lazy {
        OrtSession.SessionOptions().use { opt ->
            opt.setIntraOpNumThreads(2)
            env.createSession(asset("rec.onnx","48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b"),opt)
        }
    }
    private val loaded by lazy { OpenCVLoader.initLocal() }
    override fun close() { if(session.isInitialized()) session.value.close() }
    private val learning=ctx.getSharedPreferences("fieldCorrections",0)
    fun photo(b:Bitmap,early:((String,String)->Unit)?=null):Reading? {
        check(loaded)
        return Memory().use { m ->
            val rgba=m.mat(); val gray=m.mat(); Utils.bitmapToMat(b,rgba)
            CV.cvtColor(rgba,gray,CV.COLOR_RGBA2GRAY); scan(gray,true,early)
        }
    }
    fun frame(bytes:ByteArray,w:Int,h:Int,rotation:Int):Reading? {
        check(loaded)
        return Memory().use { m ->
            val src=m.keep(Mat(h,w,CvType.CV_8UC1));src.put(0,0,bytes)
            val gray=m.mat()
            if(rotation==0) scan(src,false) else {
                Core.rotate(src,gray,when(rotation){90->Core.ROTATE_90_CLOCKWISE;180->Core.ROTATE_180;else->Core.ROTATE_90_COUNTERCLOCKWISE})
                scan(gray,false)
            }
        }
    }
    // Never cut inside a field: only extend the search window outward. Font
    // strokes may be faint at either end, so glyph-level trimming is unsafe.
    private fun expandedWindow(image:Mat,box:Rect,guard:Rect,mem:Memory):Pair<Rect,Mat>? {
        val margin=max(3,box.height*2/3)
        val left=max(0,box.x-margin)
        val right=min(image.cols(),max(guard.x+guard.width,box.x+box.width)+margin/2)
        val top=max(0,guard.y);val bottom=min(image.rows(),guard.y+guard.height)
        if(right-left<max(8,box.width/2) || bottom-top<box.height/2)return null
        val rect=Rect(left,top,right-left,bottom-top)
        return rect to mem.keep(image.submat(rect))
    }
    private fun scan(src:Mat,still:Boolean,early:((String,String)->Unit)?=null):Reading? = Memory().use { m ->
        val profile=template
        fun readFields(image:Mat,ma:Rect,sb:Rect,lines:FloatArray,crop:Bitmap?,tracked:Boolean=true):Reading? {
            val options=mutableListOf<List<String>>()
            var clear=true
            val regions=mutableListOf<Pair<Rect,Rect>>()
            val inkMask=m.mat();CV.threshold(image,inkMask,0.0,255.0,CV.THRESH_BINARY_INV or CV.THRESH_OTSU)
            fun protect(box:Rect):Pair<Rect,Mat> {
                var x=box.x;var y=box.y;var right=x+box.width;var bottom=y+box.height
                val mask=inkMask
                val dx=max(2,box.height/3);val dy=max(2,box.height/8)
                // Search for clean margins, but do not follow a table rule indefinitely.
                fun ink(l:Int,t:Int,r:Int,b:Int):Boolean {
                    val vertical=r-l<=2
                    val ix=if(vertical)0 else (r-l)/10
                    val iy=if(vertical)(b-t)/7 else 0
                    val band=mask.submat(t+iy,b-iy,l+ix,r-ix)
                    return try { val density=Core.countNonZero(band).toDouble()/band.total();density in (if(vertical).19 else .12)..0.88 } finally {band.release()}
                }
                val lo=max(0,x-dx);val hi=min(image.cols(),right+dx)
                val up=max(0,y-dy);val down=min(image.rows(),bottom+dy)
                while(x>lo && ink(x,y,min(x+2,right),bottom))x--
                while(right<hi && ink(max(x,right-2),y,right,bottom))right++
                while(y>up && ink(x,y,right,min(y+2,bottom)))y--
                while(bottom<down && ink(x,max(y,bottom-2),right,bottom))bottom++
                if((x==0 && ink(x,y,x+1,bottom)) || (right==image.cols() && ink(right-1,y,right,bottom)) ||
                    (y==0 && ink(x,y,right,y+1)) || (bottom==image.rows() && ink(x,bottom-1,right,bottom)))clear=false
                val pad=max(2,box.height/18)
                x=max(0,x-pad);right=min(image.cols(),right+pad)
                val corrected=Rect(x,y,right-x,bottom-y);regions.add(box to corrected)
                val result=m.keep(image.submat(corrected))
                val lap=m.mat();CV.Laplacian(result,lap,CvType.CV_32F)
                val avg=m.keep(MatOfDouble());val dev=m.keep(MatOfDouble());Core.meanStdDev(lap,avg,dev)
                if(dev.toArray()[0]<5.0)clear=false
                return corrected to result
            }
            val a=m.keep(image.submat(ma));val b=m.keep(image.submat(sb))
            val guardedA=protect(ma);val guardedB=protect(sb)
            val attempts=mutableListOf<Pair<String,Bitmap>>()
            fun runField(sn:Boolean,label:String,mat:Mat,scale:Double):Pair<String,Float>{
                var input:Bitmap?=null
                val start=android.os.SystemClock.elapsedRealtime()
                val result=recognize(mat,scale){if(still)input=Bitmap.createBitmap(it.cols(),it.rows(),Bitmap.Config.ARGB_8888).also { bmp->Utils.matToBitmap(it,bmp) }}
                input?.let { bmp->
                    val ms=android.os.SystemClock.elapsedRealtime()-start
                    val title=if(sn)"编号" else "型号"
                    attempts.add("$title $label · ${result.first.take(40)} · ${"%.1f".format(result.second*100)}% · $ms ms" to bmp)
                }
                return result
            }
            val first=runField(false,"全框",a,1.35);val second=runField(true,"全框",b,1.35)
            early?.invoke(first.first,second.first)
            var safe=still && clear && tracked
            fun checkField(sn:Boolean,box:Rect,guarded:Pair<Rect,Mat>,one:Pair<String,Float>):Pair<String,Float> {
                val guard=guarded.first
                if(!still && profile.matches(one.first,sn) && one.second>=.90f)return one
                val frequent=still && learning.getInt("${profile.id}:$sn",0)>=2
                // Confirm on an outward-expanded protection box, never an
                // inward crop that could drop faint leading or trailing glyphs.
                val second=runField(sn,"保护框",guarded.second,1.5)
                val agree=doubleReadOk(one,second,profile,sn)
                if(agree && !frequent && clear){
                    options.add(listOf(one.first));return one.first to minOf(one.second,second.second)
                }
                val reads=mutableListOf(one,second)
                if(enhance){
                    val enhanced=m.mat();CV.equalizeHist(guarded.second,enhanced)
                    reads.add(runField(sn,"增强",enhanced,1.5))
                }
                // Fixed-margin expansion adds labels and table rules, so only
                // spend it on fields that actually disagree or were corrected before.
                if(!agree || frequent){
                    val wider=expandedWindow(image,box,guard,m)
                    if(wider!=null)reads.add(runField(sn,"扩边",wider.second,1.5))
                }
                val order=ranked(reads,profile,sn)
                val accepted=consensus(reads,profile,sn)
                if(accepted==null)safe=false
                options.add(order.map {it.first}.filter {profile.matches(it,sn)})
                return accepted?:order.firstOrNull()?:one
            }
            val model=checkField(false,ma,guardedA,first);val serial=checkField(true,sb,guardedB,second)
            val ok=profile.matches(model.first,false) && profile.matches(serial.first,true)
            if(!still && !ok && profile.id!="default")clear=false
            if(still){
                val scale=min(1.0,800.0/image.cols());val small=m.mat()
                CV.resize(image,small,Size(),scale,scale);val overlay=m.mat();CV.cvtColor(small,overlay,CV.COLOR_GRAY2RGBA)
                for((old,new) in regions){
                    fun mark(r:Rect,color:Scalar){CV.rectangle(overlay,Point(r.x*scale,r.y*scale),Point((r.x+r.width)*scale,(r.y+r.height)*scale),color,2)}
                    mark(old,Scalar(255.0,176.0,50.0,255.0));mark(new,Scalar(20.0,220.0,165.0,255.0))
                }
                val sample=Bitmap.createBitmap(overlay.cols(),overlay.rows(),Bitmap.Config.ARGB_8888);Utils.matToBitmap(overlay,sample)
                val reasons=listOfNotNull(if(!clear)"清晰度/边缘" else null,if(!tracked)"未定位" else null,if(!ok)"不符合模板规则" else null)
                val verdict=if(safe && ok && reasons.isEmpty())"判定通过" else "需核对"+(if(reasons.isEmpty())"（读数冲突）" else "："+reasons.joinToString("、"))
                attempts.add(0,"橙：初始框  绿：保护后 · clear=${if(clear)"是" else "否"} · ${verdict}" to sample)
            }
            return Reading(model.first,serial.first,min(model.second,serial.second),lines,crop,safe && ok,if(still)proofSheet(attempts) else null,options,clear,tracked)
        }
        fun fallback():Reading? {
            if(profile.id=="default")return null
            val boxes=profile.boxes(src.cols().toFloat()/src.rows())
            fun region(r:NormRect):Rect {
                val x=(r.x*src.cols()).toInt().coerceIn(0,src.cols()-1)
                val y=(r.y*src.rows()).toInt().coerceIn(0,src.rows()-1)
                return Rect(x,y,(r.w*src.cols()).roundToInt().coerceIn(1,src.cols()-x),(r.h*src.rows()).roundToInt().coerceIn(1,src.rows()-y))
            }
            val a=region(boxes[1]);val b=region(boxes[2])
            if(min(a.height,b.height)<8)return null
            val lines=boxes.flatMap { r->listOf(r.x,r.y,r.x+r.w,r.y,r.x+r.w,r.y+r.h,r.x,r.y+r.h) }.toFloatArray()
            val crop=if(still){val p=m.keep(src.submat(region(boxes[0])));Bitmap.createBitmap(p.cols(),p.rows(),Bitmap.Config.ARGB_8888).also { Utils.matToBitmap(p,it) }}else null
            return readFields(src,a,b,lines,crop,false)
        }
        val scale=720.0/src.cols();val small=m.mat()
        CV.resize(src,small,Size(720.0,round(src.rows()*scale)),0.0,0.0,CV.INTER_AREA)
        val edge=m.mat();val adaptive=m.mat();val blurred=m.mat()
        CV.GaussianBlur(small,blurred,Size(3.0,3.0),0.0);CV.Canny(blurred,edge,35.0,105.0)
        CV.adaptiveThreshold(small,adaptive,255.0,0,1,35,9.0)
        val kernel=m.keep(CV.getStructuringElement(CV.MORPH_RECT,Size(3.0,3.0)))
        val dst=m.keep(MatOfPoint2f(Point(),Point(999.0,0.0),Point(999.0,459.0),Point(0.0,459.0)))
        val candidate=m.mat();val dark=m.mat();val values=ByteArray(460000)
        var best=0.0; var chosen:Array<Point>?=null
        var weak=0.0; var weakCorners:Array<Point>?=null
        var near=Double.MAX_VALUE;var alternative:Array<Point>?=null
        val guide=profile.boxes(src.cols().toFloat()/src.rows())[0]
        for(mask in listOf(edge,adaptive)) {
            CV.morphologyEx(mask,mask,CV.MORPH_CLOSE,kernel)
            val contours=ArrayList<MatOfPoint>()
            try {
                CV.findContours(mask,contours,m.mat(),CV.RETR_LIST,CV.CHAIN_APPROX_SIMPLE)
                for(co in contours) {
                    if(CV.contourArea(co)<15000) continue
                    val shapes=ArrayList<Array<Point>>()
                    val poly=m.keep(MatOfPoint2f(*co.toArray()));val q=m.keep(MatOfPoint2f())
                    CV.approxPolyDP(poly,q,.025*CV.arcLength(poly,true),true)
                    if(q.total()==4L && CV.isContourConvex(m.keep(MatOfPoint(*q.toArray())))) shapes.add(q.toArray())
                    // Irregular corners or a fold in the photo can add vertices;
                    // simplify the convex hull until it becomes a clean quad.
                    if(shapes.isEmpty()){
                        val hullIdx=MatOfInt();CV.convexHull(co,hullIdx)
                        val idx=hullIdx.toArray();hullIdx.release()
                        val sourcePts=co.toArray();val hullPts=Array(idx.size){sourcePts[idx[it]]}
                        val hullLine=m.keep(MatOfPoint2f(*hullPts));val perimeter=CV.arcLength(hullLine,true)
                        for(eps in doubleArrayOf(.03,.04,.05,.06,.08,.10)){
                            val hq=m.keep(MatOfPoint2f());CV.approxPolyDP(hullLine,hq,eps*perimeter,true)
                            if(hq.total()==4L && CV.isContourConvex(m.keep(MatOfPoint(*hq.toArray())))){shapes.add(hq.toArray());break}
                        }
                    }
                    for(points in shapes){
                    val first=points.indices.minBy { points[it].x+points[it].y }
                    val dir=if(points[(first+1)%4].x>points[(first+3)%4].x) 1 else -1
                    val corners=Array(4){points[(first+it*dir+4)%4]}
                    val lengths=DoubleArray(4){ val a=corners[it];val b=corners[(it+1)%4];hypot(a.x-b.x,a.y-b.y) }
                    val aspect=(lengths[0]+lengths[2])/(lengths[1]+lengths[3])
                    if(profile.id!="default"){
                        val error=corners.indices.maxOf {i->
                            hypot((corners[i].x/small.cols()-guide.x)/guide.w-(if(i==1||i==2)1 else 0),
                                (corners[i].y/small.rows()-guide.y)/guide.h-(if(i>=2)1 else 0))
                        }
                        if(error<.29 && error<near){near=error;alternative=corners}
                        if(error>.45)continue
                    }
                    if(aspect !in 1.55..2.65) continue
                    val t=m.keep(CV.getPerspectiveTransform(m.keep(MatOfPoint2f(*corners)),dst))
                    CV.warpPerspective(small,candidate,t,Size(1000.0,460.0));CV.adaptiveThreshold(candidate,dark,255.0,0,1,31,12.0)
                    dark.get(0,0,values)
                    fun row(a:Int,b:Int)=(a..b).maxOf { y -> (0..999).count { values[y*1000+it].toInt()!=0 } }/1000.0
                    val bars=listOf(137,246,356).map { row(it-12,it+12) }
                    val vertical=(405..449).maxOf { x -> (145..349).count { values[it*1000+x].toInt()!=0 } }/205.0
                    val score=bars.sum()+vertical+.45*(row(0,13)+row(446,459))
                    if(score>best && bars.min()>.4 && vertical>.4) { best=score;chosen=corners }
                    // Keep the best geometry even when thin table rules are weak;
                    // OCR and template validation decide whether it is usable.
                    if(profile.id=="default" && score>weak){ weak=score;weakCorners=corners }
                    }
                }
            } finally { contours.forEach { it.release() } }
            if(best>4.8) break
        }
        val weakOnly=best<3.05 && profile.id=="default" && weakCorners!=null
        val corners=(when {
            best>=3.05 -> chosen
            profile.id=="default" -> weakCorners
            else -> alternative
        }) ?: return@use fallback()
        val original=m.keep(MatOfPoint2f(*corners.map { Point(it.x/scale,it.y/scale) }.toTypedArray()))
        val t=m.keep(CV.getPerspectiveTransform(original,dst));val plate=m.mat()
        CV.warpPerspective(src,plate,t,Size(1000.0,460.0))
        val selected=profile
        fun rect(r:NormRect):Rect {
            val c=r.clamp();val x=(c.x*1000).toInt().coerceIn(0,998);val y=(c.y*460).toInt().coerceIn(0,458)
            val w=(c.w*1000).toInt().coerceIn(1,1000-x);val h=(c.h*460).toInt().coerceIn(1,460-y)
            return Rect(x,y,w,h)
        }
        val modelBox=rect(selected.model);val serialBox=rect(selected.serial)
        val boxes=listOf(Rect(0,0,999,459),modelBox,serialBox)
        val coords=m.keep(MatOfPoint2f(*boxes.flatMap { listOf(it.tl(),Point(it.br().x,it.tl().y),it.br(),Point(it.tl().x,it.br().y)) }.toTypedArray()))
        val mapped=m.keep(MatOfPoint2f());Core.perspectiveTransform(coords,mapped,m.keep(t.inv()))
        val lines=mapped.toArray().flatMap { listOf((it.x/src.cols()).toFloat(),(it.y/src.rows()).toFloat()) }.toFloatArray()
        val crop=if(still) Bitmap.createBitmap(1000,460,Bitmap.Config.ARGB_8888).also { Utils.matToBitmap(plate,it) } else null
        val reading=readFields(plate,boxes[1],boxes[2],lines,crop)
        if(weakOnly){
            val usable=reading!=null && profile.matches(reading.model,false) && profile.matches(reading.serial,true) &&
                reading.score>=.95f && Vote.valid(reading.model,reading.serial)
            if(!usable) return@use fallback()
        }
        reading
    }
    private fun recognize(field:Mat,ratio:Double,inspect:(Mat)->Unit):Pair<String,Float> = Memory().use { m ->
        val norm=m.mat();Core.normalize(field,norm,0.0,255.0,Core.NORM_MINMAX)
        val padded=m.mat();Core.copyMakeBorder(norm,padded,6,6,7,7,Core.BORDER_CONSTANT,Scalar(255.0))
        val w=round(48.0*ratio*padded.cols()/padded.rows()).toInt().coerceIn(16,1280);val resized=m.mat()
        CV.resize(padded,resized,Size(w.toDouble(),48.0));val bytes=ByteArray(w*48);resized.get(0,0,bytes)
        inspect(resized)
        val input=FloatArray(bytes.size*3){(bytes[it%bytes.size].toInt() and 255)/127.5f-1f}
        val s=session.value
        OnnxTensor.createTensor(env,FloatBuffer.wrap(input),longArrayOf(1,3,48,w.toLong())).use { tensor ->
            s.run(mapOf(s.inputNames.first() to tensor)).use { result ->
                @Suppress("UNCHECKED_CAST") val frames=(result[0].value as Array<Array<FloatArray>>)[0]
                val text=StringBuilder();var prev=-1;var sum=0f;var count=0
                for(row in frames) {
                    var idx=0;for(i in 1 until row.size) if(row[i]>row[idx]) idx=i
                    if(idx!=0 && idx!=prev) { text.append(keys[idx]);sum+=row[idx];count++ };prev=idx
                }
                text.toString().trim().uppercase() to sum/max(1,count)
            }
        }
    }
}
