package com.example.labelscan

import android.graphics.ImageFormat
import androidx.camera.core.ImageProxy
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * B 版实时检测：OpenCV 边缘检测 + 四边形定位。
 * 用 Y 通道 → 高斯模糊 → Canny 边缘 → findContours → approxPolyDP 取四边形 →
 * 按面积/长宽比/填充率评分，取最优四边形。
 */
object CvPlateTracker {

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val cx: Float get() = (left + right) / 2f
        val cy: Float get() = (top + bottom) / 2f
    }

    private var initialized = false

    /** 初始化 OpenCV（本地库） */
    fun init(): Boolean {
        if (initialized) return true
        val ok = runCatching { OpenCVLoader.initLocal() }.getOrDefault(false)
        initialized = ok
        return ok
    }

    /** 分析一帧 YUV，返回最像铭牌的矩形（归一化 0..1，帧坐标）。 */
    fun detect(frame: ImageProxy): Box? {
        if (frame.format != ImageFormat.YUV_420_888) return null
        if (!initialized && !init()) return null
        val w = frame.width
        val h = frame.height
        if (w <= 0 || h <= 0) return null

        // 缩小到 ~320 宽
        val scale = 320f / maxOf(w, h)
        val sw = (w * scale).toInt().coerceAtLeast(16)
        val sh = (h * scale).toInt().coerceAtLeast(16)

        val src = yuvToMat(frame, sw, sh) ?: return null
        val gray = Mat()
        val blur = Mat()
        val edges = Mat()
        try {
            Imgproc.cvtColor(src, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.GaussianBlur(gray, blur, Size(5.0, 5.0), 1.5)
            Imgproc.Canny(blur, edges, 50.0, 150.0)
            Imgproc.dilate(edges, edges, Mat(), Point(-1.0, -1.0), 1)

            val contours = ArrayList<MatOfPoint>()
            Imgproc.findContours(edges, contours, Mat(), Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)

            var best: Box? = null
            var bestScore = 0.0
            val areaFrame = sw.toDouble() * sh.toDouble()
            for (c in contours) {
                val c2 = MatOfPoint2f(*c.toArray())
                val peri = Imgproc.arcLength(c2, true)
                val approx = MatOfPoint2f()
                Imgproc.approxPolyDP(c2, approx, 0.02 * peri, true)
                if (approx.total() == 4L) {
                    val pts = approx.toArray()
                    var minX = Double.MAX_VALUE; var minY = Double.MAX_VALUE
                    var maxX = -Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
                    for (p in pts) {
                        if (p.x < minX) minX = p.x; if (p.x > maxX) maxX = p.x
                        if (p.y < minY) minY = p.y; if (p.y > maxY) maxY = p.y
                    }
                    val bw = maxX - minX
                    val bh = maxY - minY
                    if (bw <= 0 || bh <= 0) continue
                    val area = bw * bh
                    val areaRatio = area / areaFrame
                    if (areaRatio < 0.02 || areaRatio > 0.65) continue
                    val ratio = bw / bh
                    val ratioScore = when {
                        ratio in 1.1..4.0 -> 1.0
                        ratio in 0.28..1.1 -> 0.65
                        else -> 0.0
                    }
                    if (ratioScore <= 0.0) continue
                    // 填充率：轮廓面积 / 包围盒面积
                    val contArea = Imgproc.contourArea(c)
                    val fill = contArea / area
                    if (fill < 0.45) continue
                    // 排除整屏宽横条
                    if (bw / sw > 0.75 && bh / sh < 0.12) continue
                    val score = area * ratioScore * fill
                    if (score > bestScore) {
                        bestScore = score
                        best = Box(
                            (minX / sw).toFloat(), (minY / sh).toFloat(),
                            (maxX / sw).toFloat(), (maxY / sh).toFloat()
                        )
                    }
                }
                c2.release(); approx.release()
            }
            return best
        } catch (t: Throwable) {
            return null
        } finally {
            src.release(); gray.release(); blur.release(); edges.release()
        }
    }

    /** Y 平面 → 灰度 Mat（RGBA 形式，单通道转灰度后即可用） */
    private fun yuvToMat(frame: ImageProxy, sw: Int, sh: Int): Mat? {
        val plane = frame.planes[0]
        val buf = plane.buffer
        val w = frame.width
        val h = frame.height
        val stepX = w.toFloat() / sw
        val stepY = h.toFloat() / sh
        val data = ByteArray(sw * sh * 4)
        for (y in 0 until sh) {
            val fy = (y * stepY).toInt()
            for (x in 0 until sw) {
                val fx = (x * stepX).toInt()
                val lum = (buf.get(fy * plane.rowStride + fx * plane.pixelStride).toInt() and 0xff).toByte()
                val idx = (y * sw + x) * 4
                data[idx] = lum; data[idx + 1] = lum; data[idx + 2] = lum; data[idx + 3] = 0xff.toByte()
            }
        }
        val mat = Mat(sh, sw, org.opencv.core.CvType.CV_8UC4)
        mat.put(0, 0, data)
        return mat
    }

    fun rotateToPortrait(box: Box, rotationDegrees: Int): Box {
        return when (rotationDegrees) {
            90 -> Box(1f - box.bottom, box.left, 1f - box.top, box.right)
            180 -> Box(1f - box.right, 1f - box.bottom, 1f - box.left, 1f - box.top)
            270 -> Box(box.top, 1f - box.right, box.bottom, 1f - box.left)
            else -> box
        }
    }
}
