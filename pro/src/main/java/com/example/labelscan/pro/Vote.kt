package com.example.labelscan.pro

class Vote {
    private var first:Reading?=null
    private var time=0L
    var count=0;private set
    fun reset(){ first=null;count=0 }
    fun accept(r:Reading?,now:Long,required:Int=3):Boolean {
        if(r==null || r.score<.90f || !valid(r.model,r.serial)) { reset();return false }
        val a=first
        if(a==null || now-time>1700 || a.serial!=r.serial || a.model!=r.model ||
            (0..7).any { kotlin.math.abs(a.lines[it]-r.lines[it])>.04f }) { first=r;count=0 }
        val limit=required.coerceIn(1,5)
        time=now;count=(count+1).coerceAtMost(limit);return count==limit
    }
    companion object {
        private val chars=Regex("[A-Z0-9][A-Z0-9./_-]*")
        fun valid(m:String,s:String)=m.length>=3 && s.length>=5 && chars.matches(m) && chars.matches(s) && s.any { it.isDigit() }
    }
}
