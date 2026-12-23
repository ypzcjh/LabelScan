package com.example.labelscan

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * 扫码式取景覆盖层（ 3 个框）：
 * - 大框（铭牌整体） + 两个条形框（型号、产品编号）
 * - 未锁定时：大框为模板默认矩形（若未检测到），条形按模板字段位置
 * - 锁定后：大框 = 检测到的铭牌区域；条形 = 在大框内按模板字段相对位置切分
 * - 对焦动画 + 变焦倍率
 */
class GuideOverlayView(ctx: Context) : View(ctx) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 5f; color = Color.parseColor("#00E676")
    }
    private val bigLockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 6f; color = Color.parseColor("#FFD54F")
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

    /** 大框默认位置（占屏幕区域） */
    private var plateDefault = RectF(0.14f, 0.28f, 0.86f, 0.72f)
    /** 模板字段在铭牌内的相对位置（0..1，相对大框） */
    private var rel1 = RectF(0.18f, 0.16f, 0.82f, 0.42f)
    private var rel2 = RectF(0.18f, 0.52f, 0.82f, 0.84f)
    private var label1 = "型号"
    private var label2 = "产品编号"

    private var focusState = 0
    private var focusCx = 0f
    private var focusCy = 0f
    private var focusStart = 0L
    private var zoomText = ""

    private var locked = false
    private var plateBox: RectF? = null

    fun setBars(fields: List<Field>) {
        if (fields.size >= 2) {
            val f1 = fields[0]; val f2 = fields[1]
            rel1 = RectF(f1.u0, f1.v0, f1.u1, f1.v1)
            rel2 = RectF(f2.u0, f2.v0, f2.u1, f2.v1)
            label1 = f1.label; label2 = f2.label
        }
        invalidate()
    }

    /** 动态锁定：大框 = 检测到铭牌区域，条形按模板相对位置切分 */
    fun setLockedBox(box: RectF?) {
        val wasLocked = locked
        locked = box != null
        plateBox = box
        if (wasLocked != locked) invalidate()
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

        // 大框：锁定后按检测框，否则用默认位置
        val big = plateBox?.let { RectF(it.left * w, it.top * h, it.right * w, it.bottom * h) }
            ?: RectF(plateDefault.left * w, plateDefault.top * h, plateDefault.right * w, plateDefault.bottom * h)

        // 两个条形：= 大框 内按模板相对位置
        val r1 = RectF(big.left + rel1.left * big.width(), big.top + rel1.top * big.height(),
                       big.left + rel1.right * big.width(), big.top + rel1.bottom * big.height())
        val r2 = RectF(big.left + rel2.left * big.width(), big.top + rel2.top * big.height(),
                       big.left + rel2.right * big.width(), big.top + rel2.bottom * big.height())
        if (r1.height() < 36f) { val cy = r1.centerY(); r1.top = cy - 18f; r1.bottom = cy + 18f }
        if (r2.height() < 36f) { val cy = r2.centerY(); r2.top = cy - 18f; r2.bottom = cy + 18f }

        // 压暗（大框外）
        paint.style = Paint.Style.FILL; paint.color = Color.argb(70, 0, 0, 0)
        c.drawRect(0f, 0f, w, big.top, paint)
        c.drawRect(0f, big.bottom, w, h, paint)
        c.drawRect(0f, big.top, big.left, big.bottom, paint)
        c.drawRect(big.right, big.top, w, big.bottom, paint)

        // 三个框
        if (locked) {
            c.drawRect(big, bigLockPaint)      // 大框：金
            c.drawRect(r1, framePaint)         // 条形：绿
            c.drawRect(r2, framePaint)
            c.drawText("已锁定", w / 2f, (big.top - 12f).coerceAtLeast(24f), lockPaint)
        } else {
            c.drawRect(big, framePaint)        // 大框：绿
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
