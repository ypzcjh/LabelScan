package com.example.labelscan.pro
import org.junit.Assert.*
import org.junit.Test
class ReviewPolicyTest {
    val t=PlateTemplate.defaults()
    val r=Reading("DYC-JQ25","C2438261226002",.99f,FloatArray(24))
    @Test fun tiedReads(){
        val short=r.serial.drop(1)
        val options=listOf(short to .998f,r.serial to .990f,r.serial to .993f,short to .955f)
        assertEquals(listOf(r.serial,short),ranked(options,t,true).map {it.first})
        assertEquals(r.serial,ranked(options.reversed(),t,true).first().first)
        assertEquals(r.serial,ranked(options.take(2),t.copy(serialPrefix="C"),true).first().first)
    }
    @Test fun missingIsNotInvented(){
        val a=listOf("2438261226003" to .998f,"438261226003" to .994f,"438261226003" to .991f,"2438261226003" to .941f)
        assertEquals("2438261226003",ranked(a,t.copy(serialPrefix="C"),true).first().first)
        assertTrue(ranked(a,t,true).none {it.first.startsWith("C")})
    }
    @Test fun fullAndEnhancedMustAgree(){
        val a="C2438261226003" to .983f
        val b="2438261226003" to .995f
        assertTrue(doubleReadOk(a,a,t,true))
        assertFalse(doubleReadOk(a,b,t,true))
        assertFalse(doubleReadOk(b,b,t.copy(serialPrefix="C"),true))
        assertFalse(doubleReadOk(b,b,t.copy(mode=2,numbers=a.first),true))
        assertFalse(doubleReadOk(a,a.first to .949f,t,true))
        assertFalse(doubleReadOk("型号DYC-JQ25" to .99f,"型号DYC-JQ25" to .99f,t,false))
        assertTrue(doubleReadOk(r.model to .991f,r.model to .95f,t,false))
    }
    @Test fun majorityRepairsSingleEnhancementConfusion(){
        val good="C2438261226002"
        val reads=listOf(good to .965f,"T2438261226002" to .952f,good to .985f,"编号C2438261226002" to .943f)
        assertEquals(good,consensus(reads,t,true)?.first)
        assertNull(consensus(listOf(good to .99f,"T2438261226002" to .98f),t,true))
        assertNull(consensus(listOf(good to .90f,good to .91f,"T2438261226002" to .99f),t,true))
        assertNull(consensus(listOf("编号C2438261226002" to .99f,"编号C2438261226002" to .98f),t,true))
        assertNull(consensus(listOf(good to .99f,good to .98f),t.copy(serialPrefix="T"),true))
    }
    @Test fun rawFieldReadsCanOutvoteEnhancementConfusion(){
        val good="DYC-JQ25" to .990f
        val confuse="DYC-JO25" to .934f
        val subject="DYC-JQ25" to .986f
        val cleaned="DYC-JQ25" to .996f
        assertEquals("DYC-JQ25",consensus(listOf(good,confuse,subject,cleaned),t,false)?.first)
        assertEquals("DYC-JQ25",consensus(listOf(good,confuse,subject),t,false)?.first)
        assertNull(consensus(listOf(good,confuse),t,false))
    }
    @Test fun knownSampleBreaksCandidateTie(){
        val t=PlateTemplate.defaults().copy(models="DYC-JQ25")
        val reads=listOf("DYC-JO25" to .990f,"DYC-JQ25" to .985f)
        assertEquals("DYC-JQ25",ranked(reads,t,false).first().first)
        assertEquals("DYC-JQ25",ranked(reads.reversed(),t,false).first().first)
    }
    @Test fun partialLabelPrefixesSupportExactRead(){
        val model="DYC-JQ25" to .993f
        val modelReads=listOf(model,"号DYC-JQ25" to .936f,"型号DYC-JQ25" to .914f)
        assertEquals("DYC-JQ25",consensus(modelReads,t,false)?.first)
        val serial="C2438261226003" to .996f
        val serialReads=listOf(serial,"编C2438261226003" to .972f,"品银C2438261226003" to .936f)
        assertEquals("C2438261226003",consensus(serialReads,t,true)?.first)
        assertNull(consensus(listOf("编C2438261226003" to .99f,"编C2438261226003" to .98f),t,true))
        assertNull(consensus(listOf(serial,"编C2438261226" to .992f),t,true))
    }
    @Test fun trimmedReadCannotOutvoteCompleteRead(){
        val full="C2438261226003" to .984f
        val short="C2438261226" to .992f
        assertNull(consensus(listOf(full,short,short),t,true))
        assertEquals(full.first,consensus(listOf(full,full,short),t,true)?.first)
    }
    @Test fun movementResetsClock(){
        val gate=HoldGate();assertEquals(400,gate.remaining(r,100,400));assertEquals(200,gate.remaining(r,300,400))
        val moved=r.copy(lines=FloatArray(24){.025f});assertEquals(400,gate.remaining(moved,500,400));assertEquals(0,gate.remaining(moved,900,400))
        assertEquals(400,gate.remaining(moved.copy(clear=false),950,400));assertEquals(400,gate.remaining(moved,1000,400));assertEquals(0,gate.remaining(r,1200,0))
    }
}
