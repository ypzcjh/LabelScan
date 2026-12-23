package com.example.labelscan

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object PlateLocator {

    data class Quad(val tl: PointF, val tr: PointF, val br: PointF, val bl: PointF) {
        fun array(): FloatArray = floatArrayOf(tl.x, tl.y, tr.x, tr.y, br.x, br.y, bl.x, bl.y)
    }
    const val PLATE_W = 1000; const val PLATE_H = 514
    private const val MAX_EDGE = 1100f; private const val MIN_AREA_RATIO = 0.012f
    private const val MIN_RATIO = 1.25f; private const val MAX_RATIO = 3.40f; private const val MIN_FILL = 0.68f

    private class Run(val x0: Int, val x1: Int, val y: Int)
    private class Agg {
        var area = 0; var minX = Int.MAX_VALUE; var maxX = Int.MIN_VALUE; var minY = Int.MAX_VALUE; var maxY = Int.MIN_VALUE
        fun add(x0: Int, x1: Int, y: Int) { area += x1 - x0 + 1; if (x0 < minX) minX = x0; if (x1 > maxX) maxX = x1; if (y < minY) minY = y; if (y > maxY) maxY = y }
    }

    fun locate(src: Bitmap): Quad? {
        val scale = min(1f, MAX_EDGE / max(src.width, src.height).toFloat())
        val w = max(1, (src.width * scale).roundToInt()); val h = max(1, (src.height * scale).roundToInt())
        val small = Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(w * h); small.getPixels(px, 0, w, 0, 0, w, h)
        val mask = ByteArray(w * h)
        for (i in px.indices) {
            val c = px[i]; val r = (c ushr 16) and 0xff; val g = (c ushr 8) and 0xff; val b = c and 0xff
            val mx = max(r, max(g, b)); val mn = min(r, min(g, b)); val lum = (r + g + b) / 3
            if (lum in 120..245 && mx - mn <= 44) mask[i] = 1
        }
        fillGapsH(mask, w, h, 16); fillGapsV(mask, w, h, 12)
        val runs = ArrayList<Run>(w * 2); val parent = ArrayList<Int>(w * 2)
        fun root(i: Int): Int { var r = i; while (parent[r] != r) { parent[r] = parent[parent[r]]; r = parent[r] }; return r }
        fun union(a: Int, b: Int) { val ra = root(a); val rb = root(b); if (ra != rb) parent[rb] = ra }
        var prevS = 0; var prevE = 0
        for (y in 0 until h) {
            val off = y * w; val rs = runs.size; var x = 0
            while (x < w) { if (mask[off + x] == 0.toByte()) { x++; continue }; val s = x; while (x < w && mask[off + x] == 1.toByte()) x++; runs.add(Run(s, x - 1, y)); parent.add(parent.size) }
            val re = runs.size
            for (i in rs until re) for (j in prevS until prevE) { val p = runs[j]; if (p.x1 >= runs[i].x0 && p.x0 <= runs[i].x1) union(i, j) }
            prevS = rs; prevE = re
        }
        val aggs = HashMap<Int, Agg>()
        for (i in runs.indices) aggs.getOrPut(root(i)) { Agg() }.add(runs[i].x0, runs[i].x1, runs[i].y)
        var bestR = -1; var bestScore = 0f
        for ((rt, a) in aggs) {
            val bw = a.maxX - a.minX + 1; val bh = a.maxY - a.minY + 1
            if (bh <= 0) continue; val ratio = bw.toFloat() / bh.toFloat(); val fill = a.area.toFloat() / (bw * bh)
            if (ratio < MIN_RATIO || ratio > MAX_RATIO || a.area < MIN_AREA_RATIO * w * h || fill < MIN_FILL) continue
            val score = a.area * fill; if (score > bestScore) { bestScore = score; bestR = rt }
        }
        if (bestR < 0) return null
        val coords = IntArray(aggs[bestR]!!.area * 2); var n = 0
        for (i in runs.indices) { if (root(i) != bestR) continue; val r = runs[i]; var x = r.x0; while (x <= r.x1) { coords[n * 2] = x; coords[n * 2 + 1] = r.y; n++; x++ } }
        if (n < 100) return null
        var iMinSum = 0; var iMaxSum = 0; var iMinDif = 0; var iMaxDif = 0
        var minSum = Int.MAX_VALUE; var maxSum = Int.MIN_VALUE; var minDif = Int.MAX_VALUE; var maxDif = Int.MIN_VALUE
        for (k in 0 until n) {
            val x = coords[k * 2]; val y = coords[k * 2 + 1]; val s = x + y; val d = x - y
            if (s < minSum) { minSum = s; iMinSum = k }; if (s > maxSum) { maxSum = s; iMaxSum = k }
            if (d < minDif) { minDif = d; iMinDif = k }; if (d > maxDif) { maxDif = d; iMaxDif = k }
        }
        val idx = listOf(iMinSum, iMaxDif, iMaxSum, iMinDif).distinct()
        if (idx.size != 4) return fallbackQuad(aggs[bestR]!!, scale)
        val p = idx.map { k -> refine(coords, n, k, 14f) }
        val tl = p.minByOrNull { it.x + it.y } ?: return null; val br = p.maxByOrNull { it.x + it.y } ?: return null
        val rest = p.filter { it !== tl && it !== br }; if (rest.size != 2) return fallbackQuad(aggs[bestR]!!, scale)
        val tr = if (rest[0].x - rest[0].y > rest[1].x - rest[1].y) rest[0] else rest[1]
        val bl = if (rest[0] === tr) rest[1] else rest[0]; val k = 1f / scale
        return Quad(PointF(tl.x * k, tl.y * k), PointF(tr.x * k, tr.y * k), PointF(br.x * k, br.y * k), PointF(bl.x * k, bl.y * k))
    }

    private fun refine(c: IntArray, n: Int, center: Int, radius: Float): PointF {
        val cx = c[center * 2].toFloat(); val cy = c[center * 2 + 1].toFloat()
        var sx = 0f; var sy = 0f; var cnt = 0; val r2 = radius * radius
        for (k in 0 until n) { val dx = c[k * 2] - cx; val dy = c[k * 2 + 1] - cy; if (dx * dx + dy * dy <= r2) { sx += c[k * 2]; sy += c[k * 2 + 1]; cnt++ } }
        return if (cnt == 0) PointF(cx, cy) else PointF(sx / cnt, sy / cnt)
    }

    private fun fallbackQuad(a: Agg, scale: Float): Quad {
        val k = 1f / scale; return Quad(PointF(a.minX * k, a.minY * k), PointF(a.maxX * k, a.minY * k), PointF(a.maxX * k, a.maxY * k), PointF(a.minX * k, a.maxY * k))
    }

    fun warp(src: Bitmap, q: Quad): Bitmap {
        val m = Matrix()
        if (!m.setPolyToPoly(q.array(), 0, floatArrayOf(0f, 0f, PLATE_W.toFloat(), 0f, PLATE_W.toFloat(), PLATE_H.toFloat(), 0f, PLATE_H.toFloat()), 0, 4))
            return Bitmap.createScaledBitmap(src, PLATE_W, PLATE_H, true)
        val out = Bitmap.createBitmap(PLATE_W, PLATE_H, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(src, m, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        return out
    }

    fun overlay(plate: Bitmap, t: Template): Bitmap {
        val out = plate.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out); val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = 0xFFE02020.toInt() }
        t.fields.forEach { f -> c.drawRect(f.u0 * plate.width, f.v0 * plate.height, f.u1 * plate.width, f.v1 * plate.height, p) }
        return out
    }

    private fun fillGapsH(m: ByteArray, w: Int, h: Int, gap: Int) {
        for (y in 0 until h) {
            val off = y * w; var x = 0
            while (x < w) {
                while (x < w && m[off + x] == 0.toByte()) x++
                if (x >= w) break; var e = x; while (e < w && m[off + e] == 1.toByte()) e++
                var nx = e; while (nx < w && m[off + nx] == 0.toByte()) nx++
                if (nx < w && nx - e <= gap) { var k = e; while (k < nx) { m[off + k] = 1; k++ } }
                x = e
            }
        }
    }

    private fun fillGapsV(m: ByteArray, w: Int, h: Int, gap: Int) {
        for (x in 0 until w) {
            var y = 0
            while (y < h) {
                while (y < h && m[y * w + x] == 0.toByte()) y++
                if (y >= h) break; var e = y; while (e < h && m[e * w + x] == 1.toByte()) e++
                var ny = e; while (ny < h && m[ny * w + x] == 0.toByte()) ny++
                if (ny < h && ny - e <= gap) { var k = e; while (k < ny) { m[k * w + x] = 1; k++ } }
                y = e
            }
        }
    }
}