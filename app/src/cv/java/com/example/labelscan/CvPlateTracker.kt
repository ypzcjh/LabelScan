package com.example.labelscan

import android.graphics.RectF
import org.opencv.android.OpenCVLoader
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.abs

object CvPlateTracker {
    private val ready by lazy { OpenCVLoader.initLocal() }
    fun detect(frame: PlateTracker): RectF? {
        check(ready) { "OpenCV 初始化失败" }
        val src = Mat(frame.h, frame.w, CvType.CV_8UC1)
        val edge = Mat(); val hierarchy = Mat()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT,Size(5.0,5.0))
        val contours = ArrayList<MatOfPoint>()
        try {
            src.put(0,0,frame.gray)
            Imgproc.GaussianBlur(src,src,Size(5.0,5.0),1.1)
            Imgproc.Canny(src,edge,28.0,84.0)
            Imgproc.morphologyEx(edge,edge,Imgproc.MORPH_CLOSE,kernel)
            Imgproc.findContours(edge,contours,hierarchy,Imgproc.RETR_LIST,Imgproc.CHAIN_APPROX_SIMPLE)
            var best: RectF? = null; var high = -1f
            for (c in contours) {
                val b = Imgproc.boundingRect(c)
                if (b.width < frame.w*.32 || b.height < 48 || b.width >= frame.w*.99) continue
                val ratio = b.width.toFloat()/b.height
                if (ratio !in 1.35f..2.65f) continue
                val fill = (abs(Imgproc.contourArea(c))/b.area()).toFloat()
                if (fill < .75f) continue
                val r = RectF(b.x.toFloat()/frame.w,b.y.toFloat()/frame.h,b.br().x.toFloat()/frame.w,b.br().y.toFloat()/frame.h)
                if (!r.contains(.5f,.5f)) continue
                val score = fill+r.width() - abs(ratio-1.95f)*.55f - abs(r.centerX()-.5f) - abs(r.centerY()-.5f)
                if (score > high) { high = score; best = r }
            }
            return best
        } finally {
            contours.forEach { it.release() }; src.release(); edge.release(); kernel.release(); hierarchy.release()
        }
    }
}
