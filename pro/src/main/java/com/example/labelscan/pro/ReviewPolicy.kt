package com.example.labelscan.pro

// Ranking is for review only. A conflicting observation never authorizes storage.
fun ranked(input:List<Pair<String,Float>>,t:PlateTemplate,sn:Boolean):List<Pair<String,Float>> {
    val groups=input.filter {it.first.isNotBlank()}.groupBy {it.first}
    val samples=if(sn)t.numbers else t.models
    val known=Rules.examples(samples)
    fun evidence(s:String)=groups.getValue(s).size
    fun restoresEdge(s:String)=groups.keys.any {short->
        (s.length-short.length) in 1..3 && (s.endsWith(short)||s.startsWith(short)) &&
            evidence(s)>=2 && groups.getValue(s).any {it.second>=.90f}
    }
    return groups.keys.sortedWith(compareByDescending<String> {t.matches(it,sn)}
        .thenByDescending {Rules.fits(it,samples,1)}
        .thenByDescending {evidence(it)}.thenByDescending {it in known}.thenByDescending {restoresEdge(it)}
        .thenByDescending {groups.getValue(it).map {p->p.second}.average()})
        .map {groups.getValue(it).maxBy {p->p.second}}
}

// A second rendering of the same field must agree before we skip recovery.
fun doubleReadOk(full:Pair<String,Float>, enhanced:Pair<String,Float>, t:PlateTemplate, sn:Boolean):Boolean =
    full.first==enhanced.first && minOf(full.second,enhanced.second)>=.95f && t.matches(full.first,sn) &&
        (t.mode!=2 || Rules.fits(full.first,if(sn)t.numbers else t.models,1))

// Accept a qualified majority across independent crops. A leading printed
// label may support an agreed value, but never substitutes for exact votes.
fun consensus(input:List<Pair<String,Float>>,t:PlateTemplate,sn:Boolean):Pair<String,Float>? {
    fun exact(raw:String):String=raw.trim().uppercase().takeIf {t.matches(it,sn)}.orEmpty()
    fun unlabeled(raw:String):String {
        val value=raw.trim().uppercase()
        if(exact(value).isNotEmpty())return ""
        val labels=if(sn)listOf("产品编号","产品编","品编号","品编","编号","序列号") else listOf("产品型号","型号","机型")
        return labels.firstOrNull {value.startsWith(it)}?.let {value.drop(it.length).trim()}
            ?.takeIf {t.matches(it,sn)}.orEmpty()
    }
    val groups=input.mapNotNull { (raw,score)->exact(raw).takeIf(String::isNotEmpty)?.let {it to score} }.groupBy {it.first}
    val known=Rules.examples(if(sn)t.numbers else t.models)
    val winner=groups.entries.maxWithOrNull(compareBy<Map.Entry<String,List<Pair<String,Float>>>> {it.value.size}
        .thenBy {it.key in known}.thenBy {it.value.map {p->p.second}.average()}) ?: return null
    val votes=winner.value.size
    val high=winner.value.count {it.second>=.93f}
    val score=winner.value.map {it.second}.average().toFloat()
    val support=input.count { (raw,s)->s>=.93f && unlabeled(raw)==winner.key }
    val agrees=votes>=2 && high>=2 && score>=.93f &&
        (if(input.size>=4)votes+support>=3 else true)
    // A trimmed read must never outvote a valid complete observation.
    val shortened=groups.keys.any {value->
        value.length in (winner.key.length+1)..(winner.key.length+3) &&
            (value.startsWith(winner.key)||value.endsWith(winner.key))
    }
    val qualifies=agrees && !shortened && (t.mode!=2 || Rules.fits(winner.key,if(sn)t.numbers else t.models,1))
    return if(qualifies)winner.key to score else null
}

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
