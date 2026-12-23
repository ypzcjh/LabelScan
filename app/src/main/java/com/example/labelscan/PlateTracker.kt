package com.example.labelscan

import android.graphics.ImageFormat
import androidx.camera.core.ImageProxy

/**
 * 实时帧检测：在 ImageAnalysis 帧中找亮色（白色铭牌）矩形区域。
 * 使用连通域而非全图包围盒，避免把背景包进来。
 */
object PlateTracker {

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val cx: Float get() = (left + right) / 2f
        val cy: Float get() = (top + bottom) / 2f
    }

    private data class Cmp(val id: Int, val x0: Int, val y0: Int, val x1: Int, val y1: Int, val count: Int, val ratio: Float) {
        val w: Int get() = x1 - x0 + 1
        val h: Int get() = y1 - y0 + 1
    }

    /**
     * 分析一帧 YUV，返回最像铭牌的亮色矩形（归一化 0..1，帧坐标）。
     */
    fun detect(frame: ImageProxy): Box? {
        if (frame.format != ImageFormat.YUV_420_888) return null
        val plane = frame.planes[0]
        val buf = plane.buffer
        val w = frame.width
        val h = frame.height
        if (w <= 0 || h <= 0) return null

        val step = 4
        val sw = w / step
        val sh = h / step
        if (sw < 8 || sh < 8) return null

        val mask = BooleanArray(sw * sh)
        for (y in 0 until sh) {
            for (x in 0 until sw) {
                val px = x * step; val py = y * step
                val lum = buf.get(py * plane.rowStride + px * plane.pixelStride).toInt() and 0xff
                mask[y * sw + x] = lum > 150
            }
        }

        val comp = IntArray(sw * sh) { -1 }
        var compCount = 0
        val stackX = IntArray(sw * sh); val stackY = IntArray(sw * sh)
        val comps = ArrayList<Cmp>()
        for (sy in 0 until sh) {
            for (sx in 0 until sw) {
                if (!mask[sy * sw + sx] || comp[sy * sw + sx] >= 0) continue
                var top = 0
                var minX = sx; var maxX = sx; var minY = sy; var maxY = sy
                var count = 0
                stackX[top] = sx; stackY[top] = sy; top++
                comp[sy * sw + sx] = compCount
                while (top > 0) {
                    top--
                    val cx = stackX[top]; val cy = stackY[top]
                    count++
                    if (cx < minX) minX = cx; if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy; if (cy > maxY) maxY = cy
                    if (cx > 0 && mask[cy * sw + cx - 1] && comp[cy * sw + cx - 1] < 0) { comp[cy * sw + cx - 1] = compCount; stackX[top] = cx - 1; stackY[top] = cy; top++ }
                    if (cx < sw - 1 && mask[cy * sw + cx + 1] && comp[cy * sw + cx + 1] < 0) { comp[cy * sw + cx + 1] = compCount; stackX[top] = cx + 1; stackY[top] = cy; top++ }
                    if (cy > 0 && mask[(cy - 1) * sw + cx] && comp[(cy - 1) * sw + cx] < 0) { comp[(cy - 1) * sw + cx] = compCount; stackX[top] = cx; stackY[top] = cy - 1; top++ }
                    if (cy < sh - 1 && mask[(cy + 1) * sw + cx] && comp[(cy + 1) * sw + cx] < 0) { comp[(cy + 1) * sw + cx] = compCount; stackX[top] = cx; stackY[top] = cy + 1; top++ }
                }
                val bw = maxX - minX + 1; val bh = maxY - minY + 1
                if (count >= 25 && bw >= 6 && bh >= 5) comps.add(Cmp(compCount, minX, minY, maxX, maxY, count, bw.toFloat() / bh.toFloat()))
                compCount++
            }
        }

        var best: Cmp? = null
        var bestScore = 0f
        for (c in comps) {
            val area = c.count.toFloat()
            val ratioScore = if (c.ratio in 1.1f..4.0f) 1f else 0.2f
            val fillX = c.w.toFloat() / sw
            val fillY = c.h.toFloat() / sh
            if (fillX > 0.92f && fillY > 0.92f) continue
            val score = area * ratioScore
            if (score > bestScore) { bestScore = score; best = c }
        }
        val b = best ?: return null
        return Box(b.x0.toFloat() / sw, b.y0.toFloat() / sh, b.x1.toFloat() / sw, b.y1.toFloat() / sh)
    }

    /**
     * 将帧坐标映射到竖屏预览。
     * rotationDegrees = 需要顺时针旋转的角度才能正立。
     * 已知旋转返回的坐标是 (u,v) 归一化后的矩形。
     */
    fun rotateToPortrait(box: Box, rotationDegrees: Int): Box {
        return when (rotationDegrees) {
            90 -> Box(1f - box.bottom, box.left, 1f - box.top, box.right)
            180 -> Box(1f - box.right, 1f - box.bottom, 1f - box.left, 1f - box.top)
            270 -> Box(box.top, 1f - box.right, box.bottom, 1f - box.left)
            else -> box
        }
    }
}
