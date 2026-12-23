package com.example.labelscan

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * 扫码式取景覆盖层：
 * - 两个绿色取景框（型号框 + 产品编号框），提示用户将标签对准
 * - 对焦动画：白色方框收拢/定格
 * - 变焦倍率显示
 */
class GuideOverlayView(ctx: Context) : View(ctx) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 5f; color = Color.parseColor("#00E676")
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 30f; textAlign = Paint.Align.CENTER
    }
    private val zoomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 28f; textAlign = Paint.Align.LEFT
    }
    private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.WHITE
    }

    /** 对焦状态：0=空闲 1=对焦中 2=对焦成功 */
    private var focusState = 0
    private var focusCx = 0f
    private var focusCy = 0f
    private var focusStart = 0L
    private var zoomText = ""

    fun showFocus(cx: Float, cy: Float) {
        focusCx = cx; focusCy = cy; focusState = 1; focusStart = System.currentTimeMillis(); invalidate()
    }

    fun focusDone() { focusState = 2; focusStart = System.currentTimeMillis(); invalidate() }

    fun setZoomText(s: String) { zoomText = s; invalidate() }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat(); val h = height.toFloat()

        // 两个取景框：型号框 (上) + 产品编号框 (下)，对应模板两个字段
        val fw = w * 0.72f; val fh = h * 0.18f
        val gap = h * 0.10f
        val cx = w / 2f
        val top1 = h * 0.5f - gap / 2f - fh
        val top2 = h * 0.5f + gap / 2f
        val rect1 = RectF(cx - fw / 2f, top1, cx + fw / 2f, top1 + fh)
        val rect2 = RectF(cx - fw / 2f, top2, cx + fw / 2f, top2 + fh)

        // 框外压暗
        paint.style = Paint.Style.FILL; paint.color = Color.argb(80, 0, 0, 0)
        c.drawRect(0f, 0f, w, top1, paint)
        c.drawRect(0f, top1 + fh, w, top2, paint)
        c.drawRect(0f, top2 + fh, w, h, paint)
        c.drawRect(0f, top1, cx - fw / 2f, top2 + fh, paint)
        c.drawRect(cx + fw / 2f, top1, w, top2 + fh, paint)

        // 绿色框 + 文字
        c.drawRect(rect1, framePaint)
        c.drawRect(rect2, framePaint)
        textPaint.textAlign = Paint.Align.LEFT
        c.drawText("型号", rect1.left + 8f, rect1.top - 10f, textPaint)
        c.drawText("产品编号", rect2.left + 8f, rect2.top - 10f, textPaint)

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
