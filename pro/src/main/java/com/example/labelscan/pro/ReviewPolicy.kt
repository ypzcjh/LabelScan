package com.example.labelscan.pro

// Ranking is for review only. A conflicting observation never authorizes storage.
fun ranked(input:List<Pair<String,Float>>,t:PlateTemplate,sn:Boolean):List<Pair<String,Float>> {
    val groups=input.filter {it.first.isNotBlank()}.groupBy {it.first}
    val samples=if(sn)t.numbers else t.models
    fun evidence(s:String)=groups.getValue(s).size
    fun restoresEdge(s:String)=groups.keys.any {short->
        (s.length-short.length) in 1..3 && (s.endsWith(short)||s.startsWith(short)) &&
            evidence(s)>=2 && groups.getValue(s).any {it.second>=.90f}
    }
    return groups.keys.sortedWith(compareByDescending<String> {t.matches(it,sn)}
        .thenByDescending {Rules.fits(it,samples,1)}
        .thenByDescending {evidence(it)}.thenByDescending {restoresEdge(it)}
        .thenByDescending {groups.getValue(it).map {p->p.second}.average()})
        .map {groups.getValue(it).maxBy {p->p.second}}
}

// A second rendering of the same field must agree before we skip recovery.
fun doubleReadOk(full:Pair<String,Float>, enhanced:Pair<String,Float>, t:PlateTemplate, sn:Boolean):Boolean =
    full.first==enhanced.first && minOf(full.second,enhanced.second)>=.95f && t.matches(full.first,sn) &&
        (t.mode!=2 || Rules.fits(full.first,if(sn)t.numbers else t.models,1))

class HoldGate {
    private var anchor:Reading?=null
    private var start=0L
    private var last=0L
    fun reset(){anchor=null}
    fun remaining(r:Reading?,now:Long,delay:Int):Int {
        if(r==null || !r.clear || !r.tracked){reset();return delay}
        val a=anchor
        if(a==null || now-last>1200 || a.model!=r.model || a.serial!=r.serial ||
            (0..7).any {k->kotlin.math.abs(a.lines[k]-r.lines[k])>.018f}){
            anchor=r;start=now
        }
        last=now
        return (delay-(now-start)).coerceAtLeast(0).toInt()
    }
}
