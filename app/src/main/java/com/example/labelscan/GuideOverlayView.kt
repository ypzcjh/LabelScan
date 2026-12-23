package com.example.labelscan

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * 扫码式取景覆盖层：
 * - 两个绿色条形框（型号条 + 产品编号条），按模板字段比例定位
 * - 对焦动画：白色方框收拢/定格
 * - 变焦倍率显示
 */
class GuideOverlayView(ctx: Context) : View(ctx) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 5f; color = Color.parseColor("#00E676")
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

    /** 两个字段条的目标区域（归一化坐标 0..1），初始与模板字段一致 */
    private var bar1 = RectF(0.18f, 0.38f, 0.82f, 0.52f)
    private var bar2 = RectF(0.18f, 0.56f, 0.82f, 0.70f)
    private var label1 = "型号"
    private var label2 = "产品编号"

    /** 对焦状态：0=空闲 1=对焦中 2=对焦成功 */
    private var focusState = 0
    private var focusCx = 0f
    private var focusCy = 0f
    private var focusStart = 0L
    private var zoomText = ""

    /** 根据模板字段更新两个条形框位置（归一化坐标） */
    fun setBars(fields: List<Field>) {
        if (fields.size >= 2) {
            val f1 = fields[0]; val f2 = fields[1]
            bar1 = RectF(f1.u0, f1.v0, f1.u1, f1.v1)
            bar2 = RectF(f2.u0, f2.v0, f2.u1, f2.v1)
            label1 = f1.label; label2 = f2.label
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

        // 两个条形框：按模板字段比例映射到屏幕
        val r1 = RectF(bar1.left * w, bar1.top * h, bar1.right * w, bar1.bottom * h)
        val r2 = RectF(bar2.left * w, bar2.top * h, bar2.right * w, bar2.bottom * h)
        // 条形框最小高度保证可见
        if (r1.height() < 36f) { val cy = r1.centerY(); r1.top = cy - 18f; r1.bottom = cy + 18f }
        if (r2.height() < 36f) { val cy = r2.centerY(); r2.top = cy - 18f; r2.bottom = cy + 18f }

        // 框外压暗
        paint.style = Paint.Style.FILL; paint.color = Color.argb(70, 0, 0, 0)
        c.drawRect(0f, 0f, w, r1.top, paint)
        c.drawRect(0f, r1.bottom, w, r2.top, paint)
        c.drawRect(0f, r2.bottom, w, h, paint)
        c.drawRect(0f, r1.top, r1.left, r1.bottom, paint)
        c.drawRect(r1.right, r1.top, w, r1.bottom, paint)
        c.drawRect(0f, r2.top, r2.left, r2.bottom, paint)
        c.drawRect(r2.right, r2.top, w, r2.bottom, paint)

        // 绿色条形框 + 标签
        c.drawRect(r1, framePaint)
        c.drawRect(r2, framePaint)
        c.drawText(label1, r1.left + 6f, (r1.top - 8f).coerceAtLeast(24f), textPaint)
        c.drawText(label2, r2.left + 6f, (r2.top - 8f).coerceAtLeast(24f), textPaint)

        // 对焦动画方框
        if (focusState != 0) {
            val elapsed = System.currentTimeMillis() - focusStart
            val size = if (focusState == 1) 80f + (elapsed % 300f) / 300f * 20f else 100f
            val alpha = if (focusState == 1) 255 else 255 - ((elapsed / 20).toInt()).coerceIn(0, 255)
            focusPaint.color = Color.argb(alpha, 255, 255, 255)
            c.drawRect(focusCx - size / 2, focusCy - size / 2, focusCx + size / 2, focusCy + size / 2, focusPaint)
            if (focusState == 2 && alpha <= 0) focusState = 0
            postInvalidateOnAnimation()
        }

        // 变焦倍率
        if (zoomText.isNotEmpty()) c.drawText(zoomText, w - 140f, h - 30f, zoomPaint)
    }
}
