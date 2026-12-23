package com.example.labelscan

import android.graphics.Bitmap

/**
 * 模板区域定义与裁切。
 * 两个红框字段的比例坐标基于 1000×514 矫正铭牌图，
 * 可从校准界面或 SharedPreferences 加载用户自定义值。
 */
class RoiTemplate {
    /**
     * 字段定义：u0/v0 左上角，u1/v1 右下角（归一化 0..1）
     * padLeft 为左边界额外缩进（纯数字字段不需要外扩）
     */
    data class Field(
        val u0: Float, val v0: Float,
        val u1: Float, val v1: Float,
        val padLeft: Float = 0.018f
    ) {
        companion object {
            /** 型号框 */
            val MODEL = Field(0.5886f, 0.3372f, 0.8937f, 0.4943f)
            /** 产品编号框（纯数字，左边界不外扩） */
            val SERIAL = Field(0.5846f, 0.5824f, 0.9606f, 0.7395f, padLeft = 0f)
        }
    }

    /**
     * 裁切字段区域。pad 为外扩余量。
     */
    fun cropField(plate: Bitmap, f: Field): Bitmap {
        val pad = 0.018f
        val x0 = ((f.u0 - if (f.padLeft >= 0f) f.padLeft else pad) * plate.width).toInt().coerceIn(0, plate.width - 2)
        val y0 = ((f.v0 - pad) * plate.height).toInt().coerceIn(0, plate.height - 2)
        val x1 = ((f.u1 + pad) * plate.width).toInt().coerceIn(x0 + 2, plate.width)
        val y1 = ((f.v1 + pad) * plate.height).toInt().coerceIn(y0 + 2, plate.height)
        return Bitmap.createBitmap(plate, x0, y0, x1 - x0, y1 - y0)
    }
}
