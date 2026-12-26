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

data class Reading(val model:String,val serial:String,val score:Float,val lines:FloatArray,val crop:Bitmap?=null,val verified:Boolean=false)

private class Memory:AutoCloseable {
    val mats=ArrayList<Mat>()
    fun <T:Mat> keep(m:T):T { mats.add(m); return m }
    fun mat()=keep(Mat())
    override fun close() { mats.asReversed().forEach { it.release() } }
}

// All calls, including close, run on a single worker.
class Recognition(private val ctx:Context):AutoCloseable {
    @Volatile var template:PlateTemplate = PlateTemplate.defaults()

    private val env by lazy { OrtEnvironment.getEnvironment() }
    private val keys by lazy { listOf("")+ctx.assets.open("keys.txt").bufferedReader().use { it.readLines() }+listOf(" ") }
    private val session = lazy {
        OrtSession.SessionOptions().use { opt ->
            opt.setIntraOpNumThreads(2)
            env.createSession(ctx.assets.open("rec.onnx").use { it.readBytes() },opt)
        }
    }
    private val loaded by lazy { OpenCVLoader.initLocal() }
    override fun close() { if(session.isInitialized()) session.value.close() }
    fun photo(b:Bitmap):Reading? {
        check(loaded)
        return Memory().use { m ->
            val rgba=m.mat(); val gray=m.mat(); Utils.bitmapToMat(b,rgba)
            CV.cvtColor(rgba,gray,CV.COLOR_RGBA2GRAY); scan(gray,true)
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
    private fun scan(src:Mat,still:Boolean):Reading? = Memory().use { m ->
        val profile=template
        if(profile.id!="default") {
            val boxes=profile.boxes(src.cols().toFloat()/src.rows())
            fun region(r:NormRect):Mat {
                val x=(r.x*src.cols()).toInt().coerceIn(0,src.cols()-1)
                val y=(r.y*src.rows()).toInt().coerceIn(0,src.rows()-1)
                return m.keep(src.submat(Rect(x,y,(r.w*src.cols()).roundToInt().coerceIn(1,src.cols()-x),(r.h*src.rows()).roundToInt().coerceIn(1,src.rows()-y))))
            }
            val a=region(boxes[1]);val b=region(boxes[2])
            if(min(a.rows(),b.rows())<8)return@use null
            val model=recognize(a);val sn=recognize(b)
            val valid=Vote.valid(model.first,sn.first) && profile.accepts(sn.first)
            if(!still && !valid)return@use null
            val verified=still && valid && listOf(a to model,b to sn).all { (field,read)->
                val other=recognize(field,1.35);other.first==read.first && other.second>=.95f
            }
            val lines=boxes.flatMap { r->listOf(r.x,r.y,r.x+r.w,r.y,r.x+r.w,r.y+r.h,r.x,r.y+r.h) }.toFloatArray()
            val crop=if(still){val p=region(boxes[0]);Bitmap.createBitmap(p.cols(),p.rows(),Bitmap.Config.ARGB_8888).also { Utils.matToBitmap(p,it) }}else null
            return@use Reading(model.first,sn.first,min(model.second,sn.second),lines,crop,verified)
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
        for(mask in listOf(edge,adaptive)) {
            CV.morphologyEx(mask,mask,CV.MORPH_CLOSE,kernel)
            val contours=ArrayList<MatOfPoint>()
            try {
                CV.findContours(mask,contours,m.mat(),CV.RETR_LIST,CV.CHAIN_APPROX_SIMPLE)
                for(co in contours) {
                    if(CV.contourArea(co)<15000) continue
                    val poly=m.keep(MatOfPoint2f(*co.toArray()));val q=m.keep(MatOfPoint2f())
                    CV.approxPolyDP(poly,q,.025*CV.arcLength(poly,true),true)
                    if(q.total()!=4L || !CV.isContourConvex(m.keep(MatOfPoint(*q.toArray())))) continue
                    val points=q.toArray();val first=points.indices.minBy { points[it].x+points[it].y }
                    val dir=if(points[(first+1)%4].x>points[(first+3)%4].x) 1 else -1
                    val corners=Array(4){points[(first+it*dir+4)%4]}
                    val lengths=DoubleArray(4){ val a=corners[it];val b=corners[(it+1)%4];hypot(a.x-b.x,a.y-b.y) }
                    if((lengths[0]+lengths[2])/(lengths[1]+lengths[3]) !in 1.55..2.65) continue
                    val t=m.keep(CV.getPerspectiveTransform(m.keep(MatOfPoint2f(*corners)),dst))
                    CV.warpPerspective(small,candidate,t,Size(1000.0,460.0));CV.adaptiveThreshold(candidate,dark,255.0,0,1,31,12.0)
                    dark.get(0,0,values)
                    fun row(a:Int,b:Int)=(a..b).maxOf { y -> (0..999).count { values[y*1000+it].toInt()!=0 } }/1000.0
                    val bars=listOf(137,246,356).map { row(it-12,it+12) }
                    val vertical=(405..449).maxOf { x -> (145..349).count { values[it*1000+x].toInt()!=0 } }/205.0
                    val score=bars.sum()+vertical+.45*(row(0,13)+row(446,459))
                    if(score>best && bars.min()>.4 && vertical>.4) { best=score;chosen=corners }
                }
            } finally { contours.forEach { it.release() } }
            if(best>4.8) break
        }
        val corners=chosen ?: return@use null
        if(best<3.05) return@use null
        val original=m.keep(MatOfPoint2f(*corners.map { Point(it.x/scale,it.y/scale) }.toTypedArray()))
        val t=m.keep(CV.getPerspectiveTransform(original,dst));val plate=m.mat()
        CV.warpPerspective(src,plate,t,Size(1000.0,460.0))
        fun field(box:Rect):Rect {
            val x=box.x;val y=box.y;val h=box.height
            val region=m.keep(plate.submat(box))
            val mask=m.mat();val stats=m.mat()
            CV.threshold(region,mask,0.0,255.0,CV.THRESH_BINARY_INV or CV.THRESH_OTSU)
            val n=CV.connectedComponentsWithStats(mask,m.mat(),stats,m.mat())
            val parts=(1 until n).map { i -> IntArray(5).also { stats.get(i,0,it);it[0]+=x } }
            val median=parts.filter { it[0] in 640..919 && it[3]>=20 && it[4]>=55 }.map{it[3]}.sorted()
            val threshold=if(median.isEmpty())40.0 else median[median.size/2]*.72
            val start=parts.filter { it[3]>=threshold && it[4]>=60 && it[2]>=5 }.minOfOrNull { it[0] }
            val left=if(start==null || start>640) x else max(x,start-9)
            return Rect(left,y,max(1,x+box.width-left),h)
        }
        val selected=template
        fun rect(r:NormRect):Rect {
            val c=r.clamp();val x=(c.x*1000).toInt().coerceIn(0,998);val y=(c.y*460).toInt().coerceIn(0,458)
            val w=(c.w*1000).toInt().coerceIn(1,1000-x);val h=(c.h*460).toInt().coerceIn(1,460-y)
            return Rect(x,y,w,h)
        }
        val modelBox=rect(selected.model);val serialBox=rect(selected.serial)
        val boxes=listOf(rect(selected.plate),field(modelBox),field(serialBox))
        val coords=m.keep(MatOfPoint2f(*boxes.flatMap { listOf(it.tl(),Point(it.br().x,it.tl().y),it.br(),Point(it.tl().x,it.br().y)) }.toTypedArray()))
        val mapped=m.keep(MatOfPoint2f());Core.perspectiveTransform(coords,mapped,m.keep(t.inv()))
        val lines=mapped.toArray().flatMap { listOf((it.x/src.cols()).toFloat(),(it.y/src.rows()).toFloat()) }.toFloatArray()
        val model=recognize(m.keep(plate.submat(boxes[1])))
        val serial=recognize(m.keep(plate.submat(boxes[2])))
        val verified=if(still && Vote.valid(model.first,serial.first)) {
            val a=recognize(m.keep(plate.submat(boxes[1])),1.35)
            val b=recognize(m.keep(plate.submat(boxes[2])),1.35)
            a.first==model.first && b.first==serial.first && min(a.second,b.second)>=.95f
        } else false
        val crop=if(still) Bitmap.createBitmap(1000,460,Bitmap.Config.ARGB_8888).also { Utils.matToBitmap(plate,it) } else null
        Reading(model.first,serial.first,min(model.second,serial.second),lines,crop,verified)
    }
    private fun recognize(field:Mat,ratio:Double=1.5):Pair<String,Float> = Memory().use { m ->
        val norm=m.mat();Core.normalize(field,norm,0.0,255.0,Core.NORM_MINMAX)
        val padded=m.mat();Core.copyMakeBorder(norm,padded,6,6,7,7,Core.BORDER_CONSTANT,Scalar(255.0))
        val w=round(48.0*ratio*padded.cols()/padded.rows()).toInt().coerceIn(16,1280);val resized=m.mat()
        CV.resize(padded,resized,Size(w.toDouble(),48.0));val bytes=ByteArray(w*48);resized.get(0,0,bytes)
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
