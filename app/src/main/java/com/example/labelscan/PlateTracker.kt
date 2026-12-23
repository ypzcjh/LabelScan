package com.example.labelscan

import android.graphics.ImageFormat
import androidx.camera.core.ImageProxy

/**
 * 实时帧检测：在 ImageAnalysis 帧中找亮色（白色铭牌）矩形区域，
 * 返回归一化坐标（0..1，已考虑图像旋转）。
 */
object PlateTracker {

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val cx: Float get() = (left + right) / 2f
        val cy: Float get() = (top + bottom) / 2f
    }

    /**
     * 分析一帧 YUV 数据，返回亮色矩形（归一化到 0..1，按帧宽高方向）。
     * 只看亮度 Y 通道，快速边缘扫描。找不到返回 null。
     */
    fun detect(frame: ImageProxy): Box? {
        if (frame.format != ImageFormat.YUV_420_888) return null
        val plane = frame.planes[0]
        val buf = plane.buffer
        val w = frame.width
        val h = frame.height
        if (w <= 0 || h <= 0) return null
        // 下采样，每 4 像素取 1
        val step = 4
        val sw = w / step
        val sh = h / step
        if (sw < 8 || sh < 8) return null

        // 亮度阈值：铭牌白色区域通常 > 150
        val bw = sw
        val mask = BooleanArray(sw * sh)
        var count = 0
        for (y in 0 until sh) {
            for (x in 0 until sw) {
                val px = x * step
                val py = y * step
                val lum = (buf.get(py * plane.rowStride + px * plane.pixelStride).toInt() and 0xff)
                val isBright = lum > 150
                mask[y * sw + x] = isBright
                if (isBright) count++
            }
        }
        if (count < sw * sh * 0.03f) return null  // 亮区太小

        // 找最大的连通亮区（简化：按行列投影找边界）
        var minX = Int.MAX_VALUE; var maxX = Int.MIN_VALUE; var minY = Int.MAX_VALUE; var maxY = Int.MIN_VALUE
        for (y in 0 until sh) {
            for (x in 0 until sw) {
                if (mask[y * sw + x]) {
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX || maxY < minY) return null
        // 排除占满全屏的亮区（可能是白墙）
        val bxx = (maxX - minX + 1).toFloat() / sw
        val byy = (maxY - minY + 1).toFloat() / sh
        if (bxx > 0.95f && byy > 0.95f) return null

        // 归一化：考虑 ImageAnalysis 默认 90° 旋转（竖屏时图像也是横的），需要交换宽高方向
        // 注意：CameraX 返回的 ImageProxy 通常是 sensor 旋转后的原始方向
        // 这里直接按帧宽高归一化，上层再做旋转映射
        return Box(minX.toFloat() / sw, minY.toFloat() / sh, maxX.toFloat() / sw, maxY.toFloat() / sh)
    }

    /** 将帧坐标系（可能横屏）映射到竖屏预览坐标 */
    fun rotateToPortrait(box: Box, rotationDegrees: Int): Box {
        return when (rotationDegrees) {
            90 -> Box(1f - box.bottom, box.cx, 1f - box.top, box.cx)  // 顺时针90 -> 竖屏
            180 -> Box(1f - box.right, 1f - box.bottom, 1f - box.left, 1f - box.top)
            270 -> Box(box.top, 1f - box.right, box.bottom, 1f - box.left)  // 逆时针90
            else -> box
        }
    }
}
