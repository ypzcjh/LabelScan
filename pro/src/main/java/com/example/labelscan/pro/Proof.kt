package com.example.labelscan.pro

import android.graphics.*

// Preserve original input pixels; labels are outside the input region.
fun proofSheet(items:List<Pair<String,Bitmap>>):Bitmap {
    val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply {textSize=22f;color=Color.WHITE}
    val w=items.maxOf {maxOf(it.second.width,pen.measureText(it.first).toInt())}+32
    val out=Bitmap.createBitmap(w,items.sumOf {it.second.height+62},Bitmap.Config.ARGB_8888)
    val canvas=Canvas(out);canvas.drawColor(Color.rgb(17,31,42))
    var y=0f
    items.forEach { (title,img)->
        canvas.drawText(title,12f,y+30f,pen)
        canvas.drawBitmap(img,12f,y+44f,null)
        y+=img.height+62f
    }
    return out
}
