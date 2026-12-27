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
    // Drop whatever printed label or noise OCR read ahead of the value.
    fun stripped(raw:String):String {
        val value=raw.trim().uppercase()
        if(exact(value).isNotEmpty())return ""
        for(i in 1 until value.length){
            val suffix=value.substring(i)
            if(t.matches(suffix,sn))return suffix
        }
        return ""
    }
    val exacts=input.mapNotNull { (raw,score)->exact(raw).takeIf(String::isNotEmpty)?.let {it to score} }
    val supports=input.mapNotNull { (raw,score)->if(score>=.93f)stripped(raw).takeIf(String::isNotEmpty)?.let {it to score} else null }
    if(exacts.isEmpty())return null
    val exactGroups=exacts.groupBy {it.first}
    val supportGroups=supports.groupBy {it.first}
    val candidates=exactGroups.keys+supportGroups.keys
    val known=Rules.examples(if(sn)t.numbers else t.models)
    fun weight(value:String)=(exactGroups[value]?.size?:0)+(supportGroups[value]?.size?:0)
    fun mean(value:String)=(exactGroups[value].orEmpty()+supportGroups[value].orEmpty()).map {it.second}.average()
    val winner=candidates.maxWithOrNull(compareBy<String> {weight(it)}.thenBy {exactGroups[it]?.size?:0}
        .thenBy {it in known}.thenBy {mean(it)}) ?: return null
    val votes=exactGroups[winner]?.size?:0
    val supportCount=supportGroups[winner]?.size?:0
    val total=votes+supportCount
    val high=exactGroups[winner].orEmpty().count {it.second>=.93f}+supportCount
    val score=exactGroups[winner]?.map {it.second}?.average()?.toFloat()?:0f
    val agrees=votes>=1 && total>=2 && high>=2 && score>=.93f &&
        (if(input.size>=4)total>=3 else true)
    // A trimmed read must never outvote a valid complete observation.
    val shortened=candidates.any {value->
        value.length in (winner.length+1)..(winner.length+3) &&
            (value.startsWith(winner)||value.endsWith(winner))
    }
    val qualifies=agrees && !shortened && (t.mode!=2 || Rules.fits(winner,if(sn)t.numbers else t.models,1))
    return if(qualifies)winner to score else null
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
