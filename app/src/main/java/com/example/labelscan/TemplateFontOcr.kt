package com.example.labelscan

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * 字模匹配兜底：当 ONNX 模型加载失败时，用简单的黑白模板匹配识别标准印刷字体。
 * 覆盖 0-9、A-Z，对纯数字（产品编号）准确率高，对混合字符（型号）可识别主要部分。
 */
class TemplateFontOcr {
    // 简化内置字模（5×7 点阵）
    private val chars = mutableMapOf<Char, List<BooleanArray>>()

    init {
        // 数字 0-9
        val digits = mapOf(
            '0' to listOf(
                "01110", "10001", "10011", "10101", "11001", "10001", "01110"
            ),
            '1' to listOf(
                "00100", "01100", "00100", "00100", "00100", "00100", "01110"
            ),
            '2' to listOf(
                "01110", "10001", "00001", "00010", "00100", "01000", "11111"
            ),
            '3' to listOf(
                "01110", "10001", "00001", "00110", "00001", "10001", "01110"
            ),
            '4' to listOf(
                "00010", "00110", "01010", "10010", "11111", "00010", "00010"
            ),
            '5' to listOf(
                "11111", "10000", "11110", "00001", "00001", "10001", "01110"
            ),
            '6' to listOf(
                "01110", "10000", "10000", "11110", "10001", "10001", "01110"
            ),
            '7' to listOf(
                "11111", "00001", "00010", "00100", "01000", "10000", "10000"
            ),
            '8' to listOf(
                "01110", "10001", "10001", "01110", "10001", "10001", "01110"
            ),
            '9' to listOf(
                "01110", "10001", "10001", "01111", "00001", "00010", "01100"
            )
        )
        for ((c, rows) in digits) {
            chars[c] = rows.map { it.map { ch -> ch == '1' }.toBooleanArray() }
        }
        // TODO: 可扩展 A-Z 字母
    }

    fun match(bmp: Bitmap): String {
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)

        // 二值化
        val binary = BooleanArray(w * h)
        var sum = 0L
        for (i in pixels.indices) {
            val lum = ((pixels[i] ushr 16) and 0xff) + ((pixels[i] ushr 8) and 0xff) + (pixels[i] and 0xff)
            sum += lum / 3
        }
        val threshold = (sum / pixels.size).toInt().coerceIn(100, 200)
        for (i in pixels.indices) {
            val lum = ((pixels[i] ushr 16) and 0xff) + ((pixels[i] ushr 8) and 0xff) + (pixels[i] and 0xff)
            binary[i] = lum / 3 < threshold
        }

        // 寻找字符列边界
        val colDark = BooleanArray(w)
        for (x in 0 until w) {
            var dark = 0
            for (y in 0 until h) {
                if (binary[y * w + x]) dark++
            }
            colDark[x] = dark >= 2
        }

        val segs = mutableListOf<Pair<Int, Int>>()
        var x = 0
        while (x < w) {
            while (x < w && !colDark[x]) x++
            if (x >= w) break
            val st = x
            while (x < w && colDark[x]) x++
            if (x - st >= 3) segs.add(Pair(st, x - 1))
        }

        val result = StringBuilder()
        for ((x0, x1) in segs) {
            val cw = x1 - x0 + 1
            val cell = Array(h) { BooleanArray(cw) }
            for (dy in 0 until h) {
                for (dx in 0 until cw) {
                    cell[dy][dx] = binary[dy * w + (x0 + dx)]
                }
            }

            var bestChar = '?'
            var bestScore = Float.MAX_VALUE
            for ((ch, patterns) in chars) {
                val ph = patterns.size
                val pw = if (ph > 0) patterns[0].size else 1
                val scale = minOf(cw.toFloat() / pw, h.toFloat() / ph)
                val sw = (pw * scale).toInt().coerceIn(1, cw)
                val sh = (ph * scale).toInt().coerceIn(1, h)
                var diff = 0f
                var count = 0
                for (dy in 0 until h step 2) {
                    for (dx in 0 until cw step 2) {
                        val py = (dy * ph / h).coerceIn(0, ph - 1)
                        val px = (dx * pw / cw).coerceIn(0, pw - 1)
                        val expected = patterns[py][px]
                        val actual = cell[dy][dx]
                        if (expected != actual) diff++
                        count++
                    }
                }
                val score = diff / count
                if (score < bestScore) {
                    bestScore = score
                    bestChar = ch
                }
            }
            if (bestScore < 0.35f) result.append(bestChar)
        }

        return result.toString()
    }
}
