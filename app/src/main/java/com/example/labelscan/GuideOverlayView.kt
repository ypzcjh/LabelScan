package com.example.labelscan

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * 扫码式取景覆盖层：
 * - 两个绿色条形框（型号条 + 产品编号条），可按模板字段定位，也支持动态锁定
 * - 对焦动画：白色方框收拢/定格
 * - 变焦倍率显示
 * - 框内检测到目标时边框变亮
 */
class GuideOverlayView(ctx: Context) : View(ctx) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 5f; color = Color.parseColor("#00E676")
    }
    private val frameLockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 7f; color = Color.parseColor("#FFD54F")
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 26f; textAlign = Paint.Align.LEFT
    }
    private val zoomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 28f; textAlign = Paint.Align.LEFT
    }
    private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.WHITE
    }
    private val lockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFD54F"); textSize = 24f; textAlign = Paint.Align.CENTER
    }

    private var bar1 = RectF(0.18f, 0.38f, 0.82f, 0.52f)
    private var bar2 = RectF(0.18f, 0.56f, 0.82f, 0.70f)
    private var label1 = "型号"
    private var label2 = "产品编号"

    private var focusState = 0
    private var focusCx = 0f
    private var focusCy = 0f
    private var focusStart = 0L
    private var zoomText = ""

    /** 是否锁定到检测到的铭牌区域 */
    private var locked = false
    /** 检测到的铭牌整体框（归一化） */
    private var plateBox: RectF? = null

    fun setBars(fields: List<Field>) {
        if (fields.size >= 2) {
            val f1 = fields[0]; val f2 = fields[1]
            bar1 = RectF(f1.u0, f1.v0, f1.u1, f1.v1)
            bar2 = RectF(f2.u0, f2.v0, f2.u1, f2.v1)
            label1 = f1.label; label2 = f2.label
        }
        invalidate()
    }

    /** 动态锁定：把两个条形框移到检测到的铭牌区域内 */
    fun setLockedBox(box: RectF?) {
        val wasLocked = locked
        locked = box != null
        plateBox = box
        if (box != null) {
            // 在铭牌区域内按上下半区放两个条形框
            val pad = 0.04f
            val midY = box.top + box.height() * 0.42f
            bar1 = RectF(box.left + pad, box.top + box.height() * 0.12f, box.right - pad, midY - 0.01f)
            bar2 = RectF(box.left + pad, midY + 0.02f, box.right - pad, box.bottom - box.height() * 0.12f)
            if (wasLocked != locked) invalidate()
        }
        invalidate()
    }

    fun showFocus(cx: Float, cy: Float) {
        focusCx = cx; focusCy = cy; focusState = 1; focusStart = System.currentTimeMillis(); invalidate()
    }

    fun focusDone() { focusState = 2; focusStart = System.currentTimeMillis(); invalidate() }

    fun setZoomText(s: String) { zoomText = s; invalidate() }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat(); val h = height.toFloat()

        val r1 = RectF(bar1.left * w, bar1.top * h, bar1.right * w, bar1.bottom * h)
        val r2 = RectF(bar2.left * w, bar2.top * h, bar2.right * w, bar2.bottom * h)
        if (r1.height() < 36f) { val cy = r1.centerY(); r1.top = cy - 18f; r1.bottom = cy + 18f }
        if (r2.height() < 36f) { val cy = r2.centerY(); r2.top = cy - 18f; r2.bottom = cy + 18f }

        paint.style = Paint.Style.FILL; paint.color = Color.argb(70, 0, 0, 0)
        c.drawRect(0f, 0f, w, r1.top, paint)
        c.drawRect(0f, r1.bottom, w, r2.top, paint)
        c.drawRect(0f, r2.bottom, w, h, paint)
        c.drawRect(0f, r1.top, r1.left, r1.bottom, paint)
        c.drawRect(r1.right, r1.top, w, r1.bottom, paint)
        c.drawRect(0f, r2.top, r2.left, r2.bottom, paint)
        c.drawRect(r2.right, r2.top, w, r2.bottom, paint)

        // 框：锁定后变金色粗框
        if (locked) {
            val pb = plateBox ?: r1
            val plateScreen = RectF(pb.left * w, pb.top * h, pb.right * w, pb.bottom * h)
            c.drawRect(plateScreen, frameLockPaint)
            c.drawRect(r1, frameLockPaint)
            c.drawRect(r2, frameLockPaint)
            c.drawText("已锁定", w / 2f, (r1.top - 10f).coerceAtLeast(24f), lockPaint)
        } else {
            c.drawRect(r1, framePaint)
            c.drawRect(r2, framePaint)
        }
        c.drawText(label1, r1.left + 6f, (r1.top - 8f).coerceAtLeast(24f), textPaint)
        c.drawText(label2, r2.left + 6f, (r2.top - 8f).coerceAtLeast(24f), textPaint)

        if (focusState != 0) {
            val elapsed = System.currentTimeMillis() - focusStart
            val size = if (focusState == 1) 80f + (elapsed % 300f) / 300f * 20f else 100f
            val alpha = if (focusState == 1) 255 else 255 - ((elapsed / 20).toInt()).coerceIn(0, 255)
            focusPaint.color = Color.argb(alpha, 255, 255, 255)
            c.drawRect(focusCx - size / 2, focusCy - size / 2, focusCx + size / 2, focusCy + size / 2, focusPaint)
            if (focusState == 2 && alpha <= 0) focusState = 0
            postInvalidateOnAnimation()
        }

        if (zoomText.isNotEmpty()) c.drawText(zoomText, w - 140f, h - 30f, zoomPaint)
    }
}
