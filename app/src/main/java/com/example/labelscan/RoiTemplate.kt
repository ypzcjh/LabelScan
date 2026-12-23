package com.example.labelscan

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject

enum class FieldKind { ALNUM_DASH, DIGITS, ANY }

data class Field(val key: String, val label: String, val u0: Float, val v0: Float, val u1: Float, val v1: Float, val kind: FieldKind)
data class Template(val fields: List<Field>)

object RoiTemplate {
    private const val PREFS = "labelscan"
    private const val KEY_TEMPLATE = "roi_template"; private const val KEY_LAST_PLATE = "last_plate"

    val DEFAULT = Template(listOf(
        Field("model", "型号", 0.5886f, 0.3372f, 0.8937f, 0.4943f, FieldKind.ALNUM_DASH),
        Field("serial", "产品编号", 0.5846f, 0.5824f, 0.9606f, 0.7395f, FieldKind.DIGITS)
    ))

    fun load(ctx: Context): Template {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TEMPLATE, null) ?: return DEFAULT
        return try {
            val arr = JSONArray(s)
            val list = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Field(o.getString("key"), o.getString("label"), o.getDouble("u0").toFloat(), o.getDouble("v0").toFloat(),
                    o.getDouble("u1").toFloat(), o.getDouble("v1").toFloat(), runCatching { FieldKind.valueOf(o.getString("kind")) }.getOrDefault(FieldKind.ANY))
            }
            if (list.size == 2) Template(list) else DEFAULT
        } catch (_: Exception) { DEFAULT }
    }

    fun save(ctx: Context, t: Template) {
        val arr = JSONArray()
        t.fields.forEach { f -> arr.put(JSONObject().apply { put("key", f.key); put("label", f.label); put("u0", f.u0.toDouble()); put("v0", f.v0.toDouble()); put("u1", f.u1.toDouble()); put("v1", f.v1.toDouble()); put("kind", f.kind.name) }) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_TEMPLATE, arr.toString()).apply()
    }

    fun reset(ctx: Context) { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_TEMPLATE).apply() }
    fun lastPlatePath(ctx: Context): String? = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_PLATE, null)
    fun setLastPlatePath(ctx: Context, path: String) { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LAST_PLATE, path).apply() }

    fun cropField(plate: Bitmap, f: Field, pad: Float = 0.018f): Bitmap {
        val padLeft = if (f.kind == FieldKind.DIGITS) 0f else pad
        val x0 = ((f.u0 - padLeft) * plate.width).toInt().coerceIn(0, plate.width - 2)
        val y0 = ((f.v0 - pad) * plate.height).toInt().coerceIn(0, plate.height - 2)
        val x1 = ((f.u1 + pad) * plate.width).toInt().coerceIn(x0 + 2, plate.width)
        val y1 = ((f.v1 + pad) * plate.height).toInt().coerceIn(y0 + 2, plate.height)
        return Bitmap.createBitmap(plate, x0, y0, x1 - x0, y1 - y0)
    }

    fun sanitize(raw: String, kind: FieldKind): String {
        val s = raw.trim().uppercase()
        return when (kind) {
            FieldKind.ALNUM_DASH -> s.filter { it in 'A'..'Z' || it in '0'..'9' || it == '-' }
            FieldKind.DIGITS -> s.filter { it in '0'..'9' }
            FieldKind.ANY -> s.filter { !it.isWhitespace() }
        }
    }
}
