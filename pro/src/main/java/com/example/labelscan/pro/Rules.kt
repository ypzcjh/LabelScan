package com.example.labelscan.pro

object Rules {
    private val split=Regex("[,，;；\\s]+")
    private val allowed=Regex("[A-Z0-9][A-Z0-9./_-]*")
    fun examples(raw:String)=raw.uppercase().split(split).filter {it.isNotBlank()}.distinct()
    fun legal(s:String,sn:Boolean)=s.length in (if(sn)5 else 3)..64 && allowed.matches(s) && (!sn || s.any {it.isDigit()})
    fun shape(s:String)=s.map {when(it){in 'A'..'Z'->'A';in '0'..'9'->'9';else->it}}.joinToString("")
    fun prefix(raw:String):String {
        val a=examples(raw);if(a.size<2)return ""
        return a.reduce { x,y->x.commonPrefixWith(y) }.takeWhile { !it.isDigit() }
    }
    fun summary(raw:String):String {
        val a=examples(raw);if(a.isEmpty())return "通用规则"
        val p=prefix(raw)
        return (if(p.isEmpty())"" else "共同开头 $p · ")+a.map {shape(it)}.distinct().joinToString(" / ")
    }
    fun fits(s:String,raw:String,mode:Int):Boolean {
        val a=examples(raw);if(a.isEmpty())return true
        val target=shape(s)
        if(mode==2)return a.any { kotlin.math.abs(it.length-s.length)<=1 }
        if(mode==0 && !s.startsWith(prefix(raw)))return false
        if(a.any {shape(it)==target})return true
        if(mode!=1)return false
        val base=target.trimEnd('9')
        val sizes=a.map {shape(it)}.filter {it.trimEnd('9')==base}.map {it.length}
        return sizes.size>1 && s.length in sizes.min()..sizes.max()
    }
}
