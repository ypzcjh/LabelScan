package com.example.labelscan.pro
import org.junit.Assert.*
import org.junit.Test
class PreciseTest {
    private val r=Reading("DYC-JQ25","C000001",.99f,FloatArray(24))
    @Test fun selectable(){for(n in 1..5){val v=Vote();for(i in 1..n)assertEquals(i==n,v.accept(r,i*150L,n))}}
    @Test fun mismatchResets(){val v=Vote();assertFalse(v.accept(r,100,2));assertFalse(v.accept(r.copy(model="DYU-JQ25"),250,2));assertFalse(v.accept(null,400,2));assertEquals(0,v.count)}
    @Test fun prefix(){val t=PlateTemplate.defaults().copy(modelPrefix="DYC-JQ",serialPrefix="C");assertTrue(t.matches(r.model,false));assertTrue(t.matches(r.serial,true));assertFalse(t.matches("DYU-JQ25",false));assertFalse(t.matches("DYC-.1Q25",false));assertFalse(t.matches("6000001",true))}
}
