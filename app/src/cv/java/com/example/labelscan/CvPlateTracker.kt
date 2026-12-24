package com.example.labelscan

import android.graphics.ImageFormat
import androidx.camera.core.ImageProxy
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * B 版实时检测（OpenCV）：
 * 用颜色阈值找"白色低饱和"区域（铭牌白底）→ 形态学闭运算把字填实成整块 →
 * 取最大连通块的外接矩形，按面积/宽高比过滤。
 * 不使用 Canny 四边形（白底黑字场景下轮廓全是字，无法成四边形）。
 */
object CvPlateTracker {

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val cx: Float get() = (left + right) / 2f
        val cy: Float get() = (top + bottom) / 2f
    }

    private var initialized = false

    fun init(): Boolean {
        if (initialized) return true
        val ok = runCatching { OpenCVLoader.initLocal() }.getOrDefault(false)
        initialized = ok
        return ok
    }

    fun detect(frame: ImageProxy): Box? {
        if (frame.format != ImageFormat.YUV_420_888) return null
        if (!initialized && !init()) return null
        val w = frame.width
        val h = frame.height
        if (w <= 0 || h <= 0) return null

        // 缩小到 ~320 宽，保证实时
        val scale = 320f / maxOf(w, h)
        val sw = (w * scale).toInt().coerceAtLeast(16)
        val sh = (h * scale).toInt().coerceAtLeast(16)

        val rgba = yuvToRgbaMat(frame, sw, sh) ?: return null
        val bgr = Mat()
        val hsv = Mat()
        val mask = Mat()
        val open = Mat()
        val closed = Mat()
        try {
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
            Imgproc.cvtColor(bgr, hsv, Imgproc.COLOR_BGR2HSV)

            // 白色：饱和度低 + 亮度高（铭牌白底）
            // HSV: S 0..255, V 0..255
            Core.inRange(hsv, Scalar(0.0, 0.0, 110.0), Scalar(179.0, 70.0, 255.0), mask)

            // 形态学闭运算：把白底里的文字/线条填实成整块
            val kOpen = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
            val kClose = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0))
            Imgproc.morphologyEx(mask, open, Imgproc.MORPH_OPEN, kOpen)
            Imgproc.morphologyEx(open, closed, Imgproc.MORPH_CLOSE, kClose)

            // 找最大连通块
            val contours = ArrayList<MatOfPoint>()
            Imgproc.findContours(closed, contours, Mat(), Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

            val areaFrame = (sw * sh).toDouble()
            var best: Rect? = null
            var bestScore = 0.0
            for (c in contours) {
                val r = Imgproc.boundingRect(c)
                val bw = r.width.toDouble()
                val bh = r.height.toDouble()
                if (bw <= 0 || bh <= 0) continue
                val area = bw * bh
                val areaRatio = area / areaFrame
                if (areaRatio < 0.03 || areaRatio > 0.75) continue
                val ratio = bw / bh
                // 支持横向(1.1~4.0)与竖向(0.4~1.1)两种铭牌
                val ratioScore = when {
                    ratio in 1.1..4.0 -> 1.0
                    ratio in 0.4..1.1 -> 0.8
                    ratio in 0.25..0.4 -> 0.4
                    else -> 0.0
                }
                if (ratioScore <= 0.0) continue
                // 填充率：轮廓面积 / 外接矩形
                val contArea = Imgproc.contourArea(c)
                val fill = (contArea / area).coerceIn(0.0, 1.0)
                if (fill < 0.35) continue
                // 排除整屏宽横条
                if (bw / sw > 0.75 && bh / sh < 0.12) continue
                val score = area * ratioScore * fill
                if (score > bestScore) {
                    bestScore = score
                    best = r
                }
            }
            val b = best ?: return null
            return Box(
                (b.x.toFloat() / sw), (b.y.toFloat() / sh),
                ((b.x + b.width).toFloat() / sw), ((b.y + b.height).toFloat() / sh)
            )
        } catch (t: Throwable) {
            return null
        } finally {
            rgba.release(); bgr.release(); hsv.release(); mask.release(); open.release(); closed.release()
        }
    }

    /** YUV_420_888 → RGBA Mat（下采样到 sw×sh），保留颜色 */
    private fun yuvToRgbaMat(frame: ImageProxy, sw: Int, sh: Int): Mat? {
        if (frame.planes.size < 3) return null
        val yP = frame.planes[0]; val uP = frame.planes[1]; val vP = frame.planes[2]
        val yB = yP.buffer; val uB = uP.buffer; val vB = vP.buffer
        val w = frame.width; val h = frame.height
        val stepX = w.toFloat() / sw
        val stepY = h.toFloat() / sh
        val data = ByteArray(sw * sh * 4)
        for (y in 0 until sh) {
            val fy = (y * stepY).toInt()
            for (x in 0 until sw) {
                val fx = (x * stepX).toInt()
                val yIdx = fy * yP.rowStride + fx * yP.pixelStride
                val yv = (yB.get(yIdx).toInt() and 0xff).toFloat()
                val ux = fx / 2; val uy = fy / 2
                val uv = (uB.get(uy * uP.rowStride + ux * uP.pixelStride).toInt() and 0xff) - 128f
                val vv = (vB.get(uy * vP.rowStride + ux * vP.pixelStride).toInt() and 0xff) - 128f
                val r = (yv + 1.402f * vv).toInt().coerceIn(0, 255)
                val g = (yv - 0.344f * uv - 0.714f * vv).toInt().coerceIn(0, 255)
                val b = (yv + 1.772f * uv).toInt().coerceIn(0, 255)
                val idx = (y * sw + x) * 4
                data[idx] = r.toByte(); data[idx + 1] = g.toByte(); data[idx + 2] = b.toByte(); data[idx + 3] = 0xff.toByte()
            }
        }
        val mat = Mat(sh, sw, CvType.CV_8UC4)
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
