package com.example.labelscan

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * 相机预览上的取景引导框：中间矩形框提示用户将铭牌对准此处。
 * 同时显示对焦十字和变焦提示。
 */
class GuideOverlayView(ctx: Context) : View(ctx) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 5f; color = Color.parseColor("#00E676")
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 34f; textAlign = Paint.Align.CENTER
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat(); val h = height.toFloat()
        // 中间取景框（宽度占 80%，高度占 40%，居中）
        val fw = w * 0.80f; val fh = h * 0.40f
        val left = (w - fw) / 2f; val top = (h - fh) / 2f
        val rect = RectF(left, top, left + fw, top + fh)

        // 半透明遮罩（框外压暗）
        paint.style = Paint.Style.FILL; paint.color = Color.argb(70, 0, 0, 0)
        c.drawRect(0f, 0f, w, top, paint)
        c.drawRect(0f, top + fh, w, h, paint)
        c.drawRect(0f, top, left, top + fh, paint)
        c.drawRect(left + fw, top, w, top + fh, paint)

        // 绿色取景框
        c.drawRect(rect, framePaint)

        // 对焦十字（中心）
        paint.color = Color.argb(160, 255, 255, 255); paint.strokeWidth = 2f
        val cx = w / 2f; val cy = h / 2f
        c.drawLine(cx - 14f, cy, cx + 14f, cy, paint)
        c.drawLine(cx, cy - 14f, cx, cy + 14f, paint)

        // 提示文字
        c.drawText("把铭牌对准绿框内", cx, top - 14f, textPaint)
    }
}
