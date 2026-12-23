package com.example.labelscan

import androidx.camera.core.ImageProxy

/**
 * locator flavor 的占位实现：不引入 OpenCV，始终返回 null。
 * 真正的 OpenCV 检测在 src/cv/java/.../CvPlateTracker.kt。
 */
object CvPlateTracker {

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val cx: Float get() = (left + right) / 2f
        val cy: Float get() = (top + bottom) / 2f
    }

    fun init(): Boolean = false

    fun detect(frame: ImageProxy): Box? = null

    fun rotateToPortrait(box: Box, rotationDegrees: Int): Box = box
}
