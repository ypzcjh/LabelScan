package com.example.labelscan.pro

import org.junit.Assert.*
import org.junit.Test

class FocusPolicyTest {
    @Test fun pendingShutterRunsOnce() {
        val p = FocusPolicy(); val t = p.begin()
        assertFalse(p.requestShot()); assertFalse(p.requestShot())
        assertTrue(p.finish(t,true,false)); assertFalse(p.finish(t,true,false))
    }
    @Test fun noCaptureAfterFailure() {
        val p = FocusPolicy(); val t = p.begin(); p.requestShot()
        assertFalse(p.finish(t,false,true)); assertFalse(p.locked)
    }
    @Test fun staleResultsCannotStealLock() {
        val p = FocusPolicy(); val first = p.begin(); val last = p.begin()
        p.finish(first,true,true); assertTrue(p.pending); assertFalse(p.locked)
        p.finish(last,true,true); assertTrue(p.locked)
        p.reset(); assertFalse(p.locked)
    }
    @Test fun resetDropsQueuedShot() {
        val p = FocusPolicy(); val t = p.begin(); p.requestShot(); p.reset()
        assertFalse(p.finish(t,true,true)); assertTrue(p.requestShot())
    }
    @Test fun zoomLimits() {
        assertEquals(1f,safeZoom(Float.NaN,1f,6f),0f)
        assertEquals(2f,safeZoom(3f,1f,2f),0f)
        assertEquals(1f,safeZoom(.5f,1f,4f),0f)
    }
}
