package com.example.labelscan.pro

class FocusPolicy {
    private var generation = 0
    var pending = false
        private set
    var locked = false
        private set
    private var queued = false
    fun begin(): Int {
        pending = true; locked = false; queued = false
        return ++generation
    }
    fun requestShot(): Boolean {
        queued = pending
        return !pending
    }
    fun current(id: Int) = id == generation && pending
    fun finish(id: Int, success: Boolean, hold: Boolean): Boolean {
        if (!current(id)) return false
        pending = false; locked = hold && success
        val shoot = queued && success
        queued = false
        return shoot
    }
    fun reset() { generation++; pending = false; locked = false; queued = false }
}

fun safeZoom(value: Float, min: Float, max: Float) =
    (if (value.isFinite()) value else 1f).coerceIn(min, max)
