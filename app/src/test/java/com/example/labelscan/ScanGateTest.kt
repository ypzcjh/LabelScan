package com.example.labelscan
import org.junit.Test
import org.junit.Assert.*

class ScanGateTest {
    private val s = ScanSample(40,IntArray(768){110})
    @Test fun tolerateSmallTranslation() {
        val moved = ScanSample(40,IntArray(768){190},listOf(s.pixels))
        assertTrue(moved.matches(s.pixels))
        assertFalse(moved.copy(shifts=emptyList()).matches(s.pixels))
    }
    @Test fun countAndTime() {
        val g = ScanGate()
        for(t in 0L..500L step 100L) assertFalse(g.accept(t,s,true))
        assertTrue(g.accept(600,s,true))
        assertFalse(g.accept(1100,s,true))
    }
    @Test fun rejectBlurMotionAndMissingTarget() {
        val g = ScanGate()
        repeat(20) {
            assertFalse(g.accept(it*100L,s.copy(detail=12),true))
            assertFalse(g.accept(it*100L,s,false))
        }
        repeat(20) { i -> assertFalse(g.accept(i*100L,ScanSample(60,IntArray(768){(i%2)*70}),true)) }
    }
}
