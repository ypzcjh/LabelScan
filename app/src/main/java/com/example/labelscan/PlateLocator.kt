package com.example.labelscan

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import java.io.File

/**
 * 铭牌区域自动定位。
 *
 * 算法：亮银灰掩膜 → 短洞填补 → 行/列扫描连通域 → 面积/宽高比/矩形度筛选 → 定位四点坐标。
 * 纯 Kotlin 实现，不依赖 OpenCV 或任何本地库。
 */
object PlateLocator {
    private const val TAG = "PlateLocator"

    /** 目标宽高比范围（裁剪前） */
    private const val MIN_ASPECT = 1.25f
    private const val MAX_ASPECT = 3.40f
    /** 最小矩形度 */
    private const val MIN_FILL = 0.68f
    /** 处理后缩略图最长边 */
    private const val MAX_DIM = 1100f

    /**
     * 从输入位图中定位铭牌绿框。
     * @return 透视矫正面 Bitmap（1000×514），或 null（未找到）
     */
    fun locate(input: Bitmap): Bitmap? {
        val sw = minOf(1.0f, MAX_DIM / maxOf(input.width, input.height))
        val w = (input.width * sw).toInt()
        val h = (input.height * sw).toInt()
        val scaled = Bitmap.createScaledBitmap(input, w, h, true)
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)

        // Step 1: 亮银灰掩膜
        val mask = BooleanArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val c = pixels[row + x]
                val r = (c ushr 16) and 0xff
                val g = (c ushr 8) and 0xff
                val b = c and 0xff
                val lum = (r + g + b) / 3f
                val mx = maxOf(r, g, b)
                val mn = minOf(r, g, b)
                mask[row + x] = lum in 120f..245f && (mx - mn) <= 44
            }
        }

        // Step 2: 水平短洞填补 (≤16px)
        for (y in 0 until h) {
            val row = y * w
            var x = 0
            while (x < w) {
                while (x < w && !mask[row + x]) x++
                if (x >= w) break
                val st = x
                while (x < w && mask[row + x]) x++
                val gap = x
                var nx = x
                while (nx < w && !mask[row + nx]) nx++
                if (nx < w && nx - gap <= 16) {
                    for (i in gap until nx) mask[row + i] = true
                }
            }
        }

        // Step 3: 垂直短洞填补 (≤12px)
        for (x in 0 until w) {
            var y = 0
            while (y < h) {
                while (y < h && !mask[y * w + x]) y++
                if (y >= h) break
                val st = y
                while (y < h && mask[y * w + x]) y++
                val gap = y
                var ny = y
                while (ny < h && !mask[ny * w + x]) ny++
                if (ny < h && ny - gap <= 12) {
                    for (i in gap until ny) mask[i * w + x] = true
                }
            }
        }

        // Step 4: 行段扫描 + 并查集连通域
        data class Run(val x0: Int, val x1: Int, val y: Int)
        val runs = mutableListOf<Run>()
        val parent = mutableListOf<Int>()
        fun root(i: Int): Int {
            var r = i
            while (parent[r] != r) {
                parent[r] = parent[parent[r]]
                r = parent[r]
            }
            return r
        }
        fun union(a: Int, b: Int) {
            val ra = root(a); val rb = root(b)
            if (ra != rb) parent[rb] = ra
        }

        var prevStart = 0
        var prevEnd = 0
        for (y in 0 until h) {
            val curStart = runs.size
            val row = y * w
            var x = 0
            while (x < w) {
                while (x < w && !mask[row + x]) x++
                if (x >= w) break
                val st = x
                while (x < w && mask[row + x]) x++
                runs.add(Run(st, x - 1, y))
                parent.add(parent.size)
            }
            val curEnd = runs.size
            // 与上一行重叠合并
            for (i in curStart until curEnd) {
                for (j in prevStart until prevEnd) {
                    if (runs[j].x1 >= runs[i].x0 && runs[j].x0 <= runs[i].x1) {
                        union(i, j)
                    }
                }
            }
            prevStart = curStart
            prevEnd = curEnd
        }

        // Step 5: 聚合连通域
        val comps = mutableMapOf<Int, IntArray>()
        for (i in runs.indices) {
            val r = root(i)
            val arr = comps.getOrPut(r) { intArrayOf(0, w, 0, h, 0) }
            val span = runs[i].x1 - runs[i].x0 + 1
            arr[0] += span
            arr[1] = minOf(arr[1], runs[i].x0)
            arr[2] = maxOf(arr[2], runs[i].x1)
            arr[3] = minOf(arr[3], runs[i].y)
            arr[4] = maxOf(arr[4], runs[i].y)
        }

        // Step 6: 筛选
        var best: IntArray? = null
        var bestScore = 0f
        val totalPx = w * h
        for ((_, arr) in comps) {
            val (area, mnX, mxX, mnY, mxY) = arr
            val bw = mxX - mnX + 1
            val bh = mxY - mnY + 1
            if (bh <= 0) continue
            val ratio = bw.toFloat() / bh
            val fill = area.toFloat() / (bw * bh)
            if (ratio < MIN_ASPECT || ratio > MAX_ASPECT) continue
            if (area < 0.012f * totalPx) continue
            if (fill < MIN_FILL) continue
            val score = area * fill
            if (score > bestScore) {
                bestScore = score
                best = arr
            }
        }

        if (best == null) {
            Log.w(TAG, "No plate region found")
            return null
        }

        // Step 7: 缩回原始坐标，裁切 + 透视矫正（简化：直接 Resize）
        val (_, mnX, mxX, mnY, mxY) = best
        val ox = (mnX / sw).toInt().coerceIn(0, input.width - 2)
        val oy = (mnY / sw).toInt().coerceIn(0, input.height - 2)
        val ow = ((mxX - mnX + 1) / sw).toInt().coerceIn(10, input.width - ox)
        val oh = ((mxY - mnY + 1) / sw).toInt().coerceIn(10, input.height - oy)
        val plate = Bitmap.createBitmap(input, ox, oy, ow, oh)
        return Bitmap.createScaledBitmap(plate, 1000, 514, true)
    }

    /** 从文件路径解码，自动旋转 */
    fun fromFile(path: String): Bitmap? {
        val opts = BitmapFactory.Options()
        opts.inJustDecodeBounds = true
        BitmapFactory.decodeFile(path, opts)
        val rotation = try {
            val exif = ExifInterface(path)
            when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } catch (e: Exception) { 0 }
        val bmp = BitmapFactory.decodeFile(path)
        if (rotation == 0 || bmp == null) return bmp
        val m = android.graphics.Matrix().apply { postRotate(rotation.toFloat()) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }
}
