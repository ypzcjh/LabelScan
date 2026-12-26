package com.example.labelscan.pro

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Outer box relative to the sample; fields relative to the outer box. */
data class PlateTemplate(
    val id: String,
    val name: String,
    val plate: NormRect,
    val model: NormRect,
    val serial: NormRect,
    val aspect: Float = 1f,
    val digits: Int = 0,
    val sample: String = "",
    val models:String="",val numbers:String="",val mode:Int=1,
    val modelPrefix:String="",val serialPrefix:String=""
) {
    fun matches(value:String,sn:Boolean)=value.startsWith(if(sn)serialPrefix else modelPrefix) && Rules.legal(value,sn) && (!sn || accepts(value)) && Rules.fits(value,if(sn)numbers else models,mode)
    fun accepts(s:String)=digits==0 || (s.length==digits && s.all { it in '0'..'9' })
    fun boxes(ratio:Float):List<NormRect> {
        val view=NormRect(0f,0f,minOf(1f,aspect/ratio),minOf(1f,ratio/aspect))
        val outer=view.copy(x=(1-view.w)/2,y=(1-view.h)/2).inside(plate)
        return listOf(outer,outer.inside(model),outer.inside(serial))
    }
    fun toJson() = JSONObject().put("id",id).put("name",name)
        .put("plate",plate.json()).put("model",model.json()).put("serial",serial.json())
        .put("aspect",aspect.toDouble()).put("digits",digits).put("sample",sample).put("models",models).put("numbers",numbers).put("mode",mode).put("mp",modelPrefix).put("sp",serialPrefix)

    companion object {
        fun fromJson(j: JSONObject) = PlateTemplate(
            j.getString("id"),j.getString("name"),NormRect.from(j.getJSONObject("plate")),
            NormRect.from(j.getJSONObject("model")),NormRect.from(j.getJSONObject("serial")),
            j.getDouble("aspect").toFloat(),j.optInt("digits"),j.optString("sample"),j.optString("models"),j.optString("numbers"),j.optInt("mode",1),j.optString("mp"),j.optString("sp")
        )
        fun defaults() = PlateTemplate("default","默认铭牌",NormRect(0f,0f,1f,1f),
            NormRect(.510f,.335f,.472f,.183f),NormRect(.550f,.598f,.432f,.174f))
    }
}
data class NormRect(val x:Float,val y:Float,val w:Float,val h:Float) {
    fun json()=JSONObject().put("x",x.toDouble()).put("y",y.toDouble()).put("w",w.toDouble()).put("h",h.toDouble())
    fun inside(r:NormRect)=NormRect(x+w*r.x,y+h*r.y,w*r.w,h*r.h)
    fun clamp():NormRect {
        val a=w.coerceIn(.01f,1f);val b=h.coerceIn(.01f,1f)
        return NormRect(x.coerceIn(0f,1f-a),y.coerceIn(0f,1f-b),a,b)
    }
    companion object { fun from(j:JSONObject)=NormRect(j.getDouble("x").toFloat(),j.getDouble("y").toFloat(),j.getDouble("w").toFloat(),j.getDouble("h").toFloat()).clamp() }
}

class TemplateStore(context: Context) {
    private val prefs=context.getSharedPreferences("plate_templates",0)
    private val key="templates"
    private val activeKey="active"
    fun all():List<PlateTemplate> = runCatching {
        val a=JSONArray(prefs.getString(key,"[]"));(0 until a.length()).map { PlateTemplate.fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList()).ifEmpty { listOf(PlateTemplate.defaults()) }
    fun active():PlateTemplate=all().firstOrNull { it.id==prefs.getString(activeKey,"default") }?:all().first()
    fun select(id:String) { prefs.edit().putString(activeKey,id).apply() }
    fun save(template:PlateTemplate) {
        val updated=all().filterNot { it.id==template.id }+template
        val a=JSONArray();updated.forEach { a.put(it.toJson()) }
        check(prefs.edit().putString(key,a.toString()).putString(activeKey,template.id).commit())
    }
}
