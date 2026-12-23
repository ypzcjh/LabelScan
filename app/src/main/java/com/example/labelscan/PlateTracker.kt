package com.example.labelscan

import android.graphics.Bitmap
import android.graphics.ImageFormat
import androidx.camera.core.ImageProxy

/**
 * A 版实时检测：把帧转 Bitmap 后复用 PlateLocator.locate()（亮度范围+低饱和+连通域+宽高比+填充率）。
 * 返回归一化坐标（0..1，帧坐标）。
 */
object PlateTracker {

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val cx: Float get() = (left + right) / 2f
        val cy: Float get() = (top + bottom) / 2f
    }

    /** 分析一帧 YUV，返回最像铭牌的矩形（归一化 0..1，帧坐标）。 */
    fun detect(frame: ImageProxy): Box? {
        if (frame.format != ImageFormat.YUV_420_888) return null
        val w = frame.width
        val h = frame.height
        if (w <= 0 || h <= 0) return null

        // 缩小到 ~320 宽再做定位，保证实时性
        val scale = 320f / maxOf(w, h)
        val sw = (w * scale).toInt().coerceAtLeast(1)
        val sh = (h * scale).toInt().coerceAtLeast(1)
        if (sw < 16 || sh < 16) return null

        val bmp = yuvToBitmap(frame, sw, sh) ?: return null
        val quad = PlateLocator.locate(bmp)
        if (quad != null) {
            val xs = floatArrayOf(quad.tl.x, quad.tr.x, quad.br.x, quad.bl.x)
            val ys = floatArrayOf(quad.tl.y, quad.tr.y, quad.br.y, quad.bl.y)
            val minX = xs.min(); val maxX = xs.max()
            val minY = ys.min(); val maxY = ys.max()
            val bw = maxX - minX; val bh = maxY - minY
            if (bw < sw * 0.08f || bh < sh * 0.08f) return null
            return Box(minX / sw, minY / sh, maxX / sw, maxY / sh)
        }
        return null
    }

    /** 把 Y 平面转成灰度 ARGB Bitmap（下采样到 sw×sh） */
    private fun yuvToBitmap(frame: ImageProxy, sw: Int, sh: Int): Bitmap? {
        val plane = frame.planes[0]
        val buf = plane.buffer
        val w = frame.width
        val h = frame.height
        val stepX = w.toFloat() / sw
        val stepY = h.toFloat() / sh
        val pixels = IntArray(sw * sh)
        for (y in 0 until sh) {
            val fy = (y * stepY).toInt()
            for (x in 0 until sw) {
                val fx = (x * stepX).toInt()
                val lum = buf.get(fy * plane.rowStride + fx * plane.pixelStride).toInt() and 0xff
                pixels[y * sw + x] = (0xff shl 24) or (lum shl 16) or (lum shl 8) or lum
            }
        }
        return Bitmap.createBitmap(pixels, sw, sh, Bitmap.Config.ARGB_8888)
    }

    /** 将帧坐标映射到竖屏预览（rotationDegrees = 需顺时针旋转角度）。 */
    fun rotateToPortrait(box: Box, rotationDegrees: Int): Box {
        return when (rotationDegrees) {
            90 -> Box(1f - box.bottom, box.left, 1f - box.top, box.right)
            180 -> Box(1f - box.right, 1f - box.bottom, 1f - box.left, 1f - box.top)
            270 -> Box(box.top, 1f - box.right, box.bottom, 1f - box.left)
            else -> box
        }
    }
}
