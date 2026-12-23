package com.example.labelscan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.abs

/** 在最近一次矫正后的铭牌上手动拖动 / 拉伸两个红框，保存为相对绿框的比例模板 */
class CalibrationActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = RoiTemplate.lastPlatePath(this)
        val bmp = path?.let { runCatching { BitmapFactory.decodeFile(it) }.getOrNull() }
        if (bmp == null) {
            Toast.makeText(this, "请先拍一张铭牌，再校准区域", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val t = RoiTemplate.load(this)
        val rects = t.fields.map { RectF(it.u0, it.v0, it.u1, it.v1) }.toMutableList()
        val editor = RoiEditorView(this, bmp, rects)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F5F6F8"))
        }
        root.addView(TextView(this).apply {
            text = "拖动框体移动；拖右下角可缩放。\n红框 = ${t.fields.getOrNull(0)?.label ?: "字段1"}，蓝框 = ${t.fields.getOrNull(1)?.label ?: "字段2"}"
            textSize = 14f
            setTextColor(Color.parseColor("#333333"))
            setPadding(dp(14), dp(12), dp(14), dp(12))
        })
        root.addView(editor, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(10), dp(8), dp(10))
        }
        bar.addView(Button(this).apply {
            text = "保存并生效"; isAllCaps = false
            setOnClickListener {
                val updated = Template(t.fields.mapIndexed { i, f ->
                    val r = rects[i]
                    f.copy(u0 = r.left, v0 = r.top, u1 = r.right, v1 = r.bottom)
                })
                RoiTemplate.save(this@CalibrationActivity, updated)
                Toast.makeText(this@CalibrationActivity, "区域已保存", Toast.LENGTH_SHORT).show()
                setResult(RESULT_OK)
                finish()
            }
        })
        bar.addView(Button(this).apply {
            text = "恢复默认"; isAllCaps = false
            setOnClickListener {
                RoiTemplate.reset(this@CalibrationActivity)
                RoiTemplate.DEFAULT.fields.forEachIndexed { i, f ->
                    rects[i].set(f.u0, f.v0, f.u1, f.v1)
                }
                editor.invalidate()
                Toast.makeText(this@CalibrationActivity, "已恢复默认比例，点\"保存并生效\"", Toast.LENGTH_SHORT).show()
            }
        })
        bar.addView(Button(this).apply { text = "取消"; isAllCaps = false; setOnClickListener { finish() } })
        root.addView(bar)
        setContentView(root)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}

private class RoiEditorView(
    ctx: Context,
    private val bmp: Bitmap,
    private val rects: MutableList<RectF>
) : View(ctx) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val colors = listOf(0xFFE02020.toInt(), 0xFF1A73E8.toInt())
    private var active = -1
    private var resize = false
    private var lastU = 0f; private var lastV = 0f

    private fun dw(): Float = width.toFloat().coerceAtLeast(1f)
    private fun dh(): Float = (width.toFloat() * bmp.height / bmp.width).coerceAtLeast(1f)

    override fun onMeasure(w: Int, h: Int) {
        val vw = MeasureSpec.getSize(w)
        setMeasuredDimension(vw, (vw.toFloat() * bmp.height / bmp.width).toInt())
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val ddw = dw(); val ddh = dh()
        c.drawBitmap(bmp, null, RectF(0f, 0f, ddw, ddh), paint)
        rects.forEachIndexed { i, r ->
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 4f; paint.color = colors[i % colors.size]
            c.drawRect(r.left * ddw, r.top * ddh, r.right * ddw, r.bottom * ddh, paint)
            paint.style = Paint.Style.FILL; paint.textSize = 30f
            c.drawText("${i + 1}", r.left * ddw + 6, (r.top * ddh - 8).coerceAtLeast(30f), paint)
            c.drawRect(r.right * ddw - 10, r.bottom * ddh - 10, r.right * ddw + 10, r.bottom * ddh + 10, paint)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val ddw = dw(); val ddh = dh()
        val u = (e.x / ddw).coerceIn(0f, 1f); val v = (e.y / ddh).coerceIn(0f, 1f)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                active = rects.indexOfFirst { u >= it.left-0.025f && u <= it.right+0.025f && v >= it.top-0.025f && v <= it.bottom+0.025f }
                if (active >= 0) { resize = abs(u - rects[active].right) < 0.06f && abs(v - rects[active].bottom) < 0.10f; lastU = u; lastV = v; performClick() }
            }
            MotionEvent.ACTION_MOVE -> if (active >= 0) {
                val du = u - lastU; val dv = v - lastV; val r = rects[active]
                if (resize) { r.right = (r.right+du).coerceIn(r.left+0.02f, 1f); r.bottom = (r.bottom+dv).coerceIn(r.top+0.02f, 1f) }
                else { val rw = r.width(); val rh = r.height(); r.offsetTo((r.left+du).coerceIn(0f, 1f-rw), (r.top+dv).coerceIn(0f, 1f-rh)) }
                lastU = u; lastV = v; invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> active = -1
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
}
