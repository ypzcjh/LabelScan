package com.example.labelscan

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.coerceAtLeast
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

class TemplateFontOcr {

    companion object {
        private const val GW = 20
        private const val GH = 32
        private const val WORK_H = 64
        private const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ-"
    }

    private val glyphs: Map<Char, FloatArray> = buildGlyphs()

    fun recognize(bmp: Bitmap, kind: FieldKind): String {
        if (bmp.width < 8 || bmp.height < 8) return ""
        val w = max(64, (bmp.width.toFloat() * WORK_H / bmp.height).roundToInt())
        val h = WORK_H
        val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
        val px = IntArray(w * h)
        scaled.getPixels(px, 0, w, 0, 0, w, h)
        val gray = FloatArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            gray[i] = 0.299f * ((c ushr 16) and 0xff) + 0.587f * ((c ushr 8) and 0xff) + 0.114f * (c and 0xff)
        }
        val th = otsu(gray) * 0.96f
        val ink = BooleanArray(w * h) { gray[it] < th }
        val rows = IntArray(h)
        val cols = IntArray(w)
        for (y in 0 until h) {
            val off = y * w
            for (x in 0 until w) if (ink[off + x]) { rows[y]++; cols[x]++ }
        }
        for (y in 0 until h) if (rows[y] > w * 0.78f) for (x in 0 until w) ink[y * w + x] = false
        for (x in 0 until w) if (cols[x] > h * 0.78f) for (y in 0 until h) ink[y * w + x] = false
        rows.fill(0); cols.fill(0)
        for (y in 0 until h) {
            val off = y * w
            for (x in 0 until w) if (ink[off + x]) { rows[y]++; cols[x]++ }
        }
        val activeRows = rows.indices.filter { rows[it] > max(1, (w * 0.012f).toInt()) }
        if (activeRows.isEmpty()) return ""
        val y0 = activeRows.first(); val y1 = activeRows.last()
        if (y1 - y0 < 6) return ""
        val raw = ArrayList<IntArray>()
        var x = 0
        while (x < w) {
            while (x < w && cols[x] == 0) x++
            if (x >= w) break
            val s = x
            while (x < w && cols[x] > 0) x++
            raw.add(intArrayOf(s, x - 1))
        }
        val segs = ArrayList<IntArray>()
        for (r in raw) {
            val last = segs.lastOrNull()
            if (last != null && r[0] - last[1] - 1 <= 2 && (r[1] - last[0] + 1) <= h * 0.55f) {
                last[1] = r[1]
            } else segs.add(intArrayOf(r[0], r[1]))
        }
        val cand = when (kind) {
            FieldKind.DIGITS -> "0123456789"
            FieldKind.ALNUM_DASH -> ALPHABET
            FieldKind.ANY -> ALPHABET
        }
        val sb = StringBuilder()
        for (seg in segs) {
            val sw = seg[1] - seg[0] + 1
            if (sw < 3 || sw > h * 1.1f) continue
            val f = feature(ink, w, seg[0], seg[1], y0, y1)
            var best = ' '
            var score = 0.30f
            for (c in cand) {
                val g = glyphs[c] ?: continue
                var s = 0f
                for (i in f.indices) s += f[i] * g[i]
                if (s > score) { score = s; best = c }
            }
            if (best != ' ') sb.append(best)
        }
        return sb.toString()
    }

    private fun feature(ink: BooleanArray, w: Int, x0: Int, x1: Int, y0: Int, y1: Int): FloatArray {
        val a = FloatArray(GW * GH)
        val sw = x1 - x0 + 1; val sh = y1 - y0 + 1
        var mean = 0f
        for (gy in 0 until GH) {
            val sy = y0 + ((gy + 0.5f) * sh / GH).toInt().coerceIn(0, sh - 1)
            for (gx in 0 until GW) {
                val sx = x0 + ((gx + 0.5f) * sw / GW).toInt().coerceIn(0, sw - 1)
                val v = if (ink[sy * w + sx]) 1f else 0f
                a[gy * GW + gx] = v; mean += v
            }
        }
        mean /= a.size
        var norm = 0f
        for (i in a.indices) { a[i] -= mean; norm += a[i] * a[i] }
        val d = sqrt(norm).coerceAtLeast(1e-6f)
        for (i in a.indices) a[i] /= d
        return a
    }

    private fun buildGlyphs(): Map<Char, FloatArray> {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            color = Color.BLACK; textSize = 36f; textAlign = Paint.Align.CENTER
        }
        val map = HashMap<Char, FloatArray>()
        for (c in ALPHABET) {
            val b = Bitmap.createBitmap(52, 52, Bitmap.Config.ARGB_8888)
            val cv = Canvas(b); cv.drawColor(Color.WHITE)
            val fm = p.fontMetrics
            cv.drawText(c.toString(), 26f, 26f - (fm.ascent + fm.descent) / 2, p)
            val px = IntArray(52 * 52); b.getPixels(px, 0, 52, 0, 0, 52, 52)
            var x0 = 52; var y0 = 52; var x1 = -1; var y1 = -1
            for (y in 0 until 52) for (x in 0 until 52) {
                val q = px[y * 52 + x]
                val lum = 0.299f * ((q ushr 16) and 0xff) + 0.587f * ((q ushr 8) and 0xff) + 0.114f * (q and 0xff)
                if (lum < 128f) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y }
            }
            if (x1 < x0 || y1 < y0) continue
            val sw = x1 - x0 + 1; val sh = y1 - y0 + 1
            val a = FloatArray(GW * GH); var mean = 0f
            for (gy in 0 until GH) for (gx in 0 until GW) {
                val sx = x0 + ((gx + 0.5f) * sw / GW).toInt().coerceIn(0, sw - 1)
                val sy = y0 + ((gy + 0.5f) * sh / GH).toInt().coerceIn(0, sh - 1)
                val q = px[sy * 52 + sx]
                val lum = 0.299f * ((q ushr 16) and 0xff) + 0.587f * ((q ushr 8) and 0xff) + 0.114f * (q and 0xff)
                val v = if (lum < 128f) 1f else 0f
                a[gy * GW + gx] = v; mean += v
            }
            mean /= a.size; var norm = 0f
            for (i in a.indices) { a[i] -= mean; norm += a[i] * a[i] }
            val d = sqrt(norm).coerceAtLeast(1e-6f)
            for (i in a.indices) a[i] /= d
            map[c] = a
        }
        return map
    }

    private fun otsu(g: FloatArray): Float {
        val hist = IntArray(256)
        for (v in g) hist[v.toInt().coerceIn(0, 255)]++
        val total = g.size; var sum = 0f
        for (i in 0..255) sum += i * hist[i]
        var sumB = 0f; var wB = 0; var maxVar = -1f; var th = 128f
        for (t in 0..255) {
            wB += hist[t]; if (wB == 0) continue
            val wF = total - wB; if (wF == 0) break
            sumB += t * hist[t]
            val mB = sumB / wB; val mF = (sum - sumB) / wF
            val v = wB.toFloat() * wF * (mB - mF) * (mB - mF)
            if (v > maxVar) { maxVar = v; th = t.toFloat() }
        }
        return th
    }
}