package com.example.labelscan

import kotlin.math.abs

data class ScanSample(val detail: Int, val pixels: IntArray)

class ScanGate {
    private var anchor: ScanSample? = null
    private var start = 0L
    private var last = 0L
    private var frames = 0
    fun reset() { anchor = null; frames = 0 }
    fun accept(now: Long, s: ScanSample, eligible: Boolean): Boolean {
        if (!eligible || s.detail < 24) { reset(); return false }
        val a = anchor
        if (a == null || now - last > 350 || s.pixels.indices.sumOf { abs(s.pixels[it]-a.pixels[it]) } > 14*s.pixels.size) {
            anchor = s; start = now; frames = 0
        }
        last = now
        return ++frames >= 5 && now-start >= 550
    }
}
