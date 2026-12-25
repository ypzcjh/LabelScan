package com.example.labelscan

import kotlin.math.abs

data class ScanSample(val detail: Int, val pixels: IntArray, val shifts: List<IntArray> = emptyList()) {
    fun matches(reference: IntArray): Boolean {
        fun close(p: IntArray): Boolean {
            var delta = 0
            for (i in reference.indices) {
                delta += abs(p[i]-reference[i])
                if (delta > 12*reference.size) return false
            }
            return true
        }
        return close(pixels) || shifts.any { close(it) }
    }
}

class ScanGate {
    private var anchor: ScanSample? = null
    private var start = 0L
    private var last = 0L
    private var frames = 0
    fun reset() { anchor = null; frames = 0 }
    fun accept(now: Long, s: ScanSample, eligible: Boolean): Boolean {
        if (!eligible || s.detail < 24) { reset(); return false }
        val a = anchor
        if (a == null || now - last > 350 || !s.matches(a.pixels)) {
            anchor = s; start = now; frames = 0
        }
        last = now
        return ++frames >= 5 && now-start >= 550
    }
}
