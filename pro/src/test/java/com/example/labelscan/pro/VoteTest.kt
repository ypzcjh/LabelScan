package com.example.labelscan.pro
import org.junit.Test
import org.junit.Assert.*
class VoteTest {
    val sample=Reading("T-200","00A-01234",.99f,FloatArray(8))
    @Test fun matchingFrames(){ val v=Vote(); assertFalse(v.accept(sample,0));assertFalse(v.accept(sample,400));assertTrue(v.accept(sample,800)) }
    @Test fun rejectDifferentOrUncertain(){
        for(b in listOf(null,sample.copy(serial="00A-01235"),sample.copy(score=.75f),sample.copy(model="?"),sample.copy(lines=FloatArray(8){.08f}))) {
            val v=Vote();v.accept(sample,0);v.accept(sample,400);assertFalse(v.accept(b,800));assertFalse(v.accept(sample,1200))
        }
    }
    @Test fun staleFrames(){val v=Vote();v.accept(sample,0);v.accept(sample,400);assertFalse(v.accept(sample,5000))}
}
