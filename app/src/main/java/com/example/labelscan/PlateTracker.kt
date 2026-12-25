package com.example.labelscan

import android.graphics.RectF
import androidx.camera.core.ImageProxy
import kotlin.math.abs

class PlateTracker(frame: ImageProxy) {
    private val crop = frame.cropRect
    private val rotation = frame.imageInfo.rotationDegrees
    private val swap = rotation % 180 != 0
    val w = if (swap) crop.height() else crop.width()
    val h = if (swap) crop.width() else crop.height()
    val gray = ByteArray(w*h)
    init {
        val plane = frame.planes[0]
        val buf = plane.buffer.duplicate()
        val dx = plane.pixelStride; val dy = plane.rowStride
        val start = buf.position() + crop.left*dx + crop.top*dy
        val lastX = (crop.width()-1)*dx; val lastY = (crop.height()-1)*dy
        val (base, step, row) = when(rotation) {
            90 -> Triple(start+lastY, -dy, dx)
            180 -> Triple(start+lastX+lastY, -dx, -dy)
            270 -> Triple(start+lastX, dy, -dx)
            else -> Triple(start, dx, dy)
        }
        for (y in 0 until h) {
            var p = base+y*row
            for (x in 0 until w) { gray[y*w+x] = buf.get(p); p += step }
        }
    }
    fun guide(): RectF {
        val width = minOf(w*.80f, h*.76f*1000/514)
        val dx = width/(2*w); val dy = width*.514f/(2*h)
        return RectF(.5f-dx,.5f-dy,.5f+dx,.5f+dy)
    }
    fun sample(r: RectF, fields: List<Field>): ScanSample {
        val signature = IntArray(32*12*2)
        val positions = IntArray(signature.size)
        var score = 100
        fields.forEachIndexed { i, f ->
            val left = ((r.left+r.width()*f.u0)*w).toInt().coerceIn(1,w-2)
            val right = ((r.left+r.width()*f.u1)*w).toInt().coerceIn(left+1,w-1)
            val top = ((r.top+r.height()*f.v0)*h).toInt().coerceIn(0,h-1)
            val bottom = ((r.top+r.height()*f.v1)*h).toInt().coerceIn(top+1,h)
            var edges = 0; var columns = 0
            for (x in left until right) {
                var hits = 0
                for (y in top until bottom) {
                    val k = y*w+x
                    val d = abs((gray[k+1].toInt() and 255)-(gray[k-1].toInt() and 255))
                    if (d >= 32) hits++
                }
                if (hits >= 2) columns++
                edges += hits
            }
            val quality = if (columns < 6 || bottom-top < 10) 0 else edges*1000/((right-left)*(bottom-top))
            score = minOf(score,quality)
            for(y in 0 until 12) for(x in 0 until 32) {
                val p = (top+y*(bottom-top)/12)*w+left+x*(right-left)/32
                positions[i*384+y*32+x] = p
                signature[i*384+y*32+x] = gray[p].toInt() and 255
            }
        }
        // Permit a small common translation, never shift the two fields independently.
        val radius = (w/220).coerceIn(1,4)
        val variants = if (score < 24) emptyList() else buildList<IntArray> {
            for (dy in -radius..radius) for (dx in -radius..radius) {
                if (dx == 0 && dy == 0) continue
                add(IntArray(positions.size) { i ->
                    val p = positions[i]
                    val x = (p%w+dx).coerceIn(0,w-1)
                    val y = (p/w+dy).coerceIn(0,h-1)
                    gray[y*w+x].toInt() and 255
                })
            }
        }
        return ScanSample(score,signature,variants)
    }
}
