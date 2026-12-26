package com.example.labelscan.pro

import android.graphics.*

// Preserve original input pixels; labels are outside the input region.
fun proofSheet(items:List<Pair<String,Bitmap>>):Bitmap {
    val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply {textSize=22f;color=Color.WHITE}
    val w=items.maxOf {maxOf(it.second.width,pen.measureText(it.first).toInt())}+32
    val out=Bitmap.createBitmap(w,items.size*110,Bitmap.Config.ARGB_8888)
    val canvas=Canvas(out);canvas.drawColor(Color.rgb(17,31,42))
    items.forEachIndexed { i,(title,img)->
        canvas.drawText(title,12f,110f*i+30f,pen)
        canvas.drawBitmap(img,12f,110f*i+44f,null)
    }
    return out
}
