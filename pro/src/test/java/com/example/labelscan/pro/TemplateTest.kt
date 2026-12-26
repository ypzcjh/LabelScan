package com.example.labelscan.pro

import org.junit.Assert.*
import org.junit.Test

class TemplateTest {
    private val t=PlateTemplate.defaults().copy(aspect=.75f,plate=NormRect(.1f,.2f,.8f,.6f),model=NormRect(.5f,.25f,.4f,.2f),digits=6)
    @Test fun fieldsFollowPlate(){
        val model=t.boxes(.75f)[1]
        assertEquals(.5f,model.x,.0001f);assertEquals(.35f,model.y,.0001f)
        assertEquals(.32f,model.w,.0001f);assertEquals(.12f,model.h,.0001f)
    }
    @Test fun noStretch(){
        val r=t.boxes(1.5f).first()
        assertEquals(.3f,r.x,.0001f);assertEquals(.4f,r.w,.0001f)
        assertEquals(.6f,r.h,.0001f)
    }
    @Test fun clampAndSerial(){
        assertEquals(NormRect(0f,.5f,1f,.5f),NormRect(-1f,2f,3f,.5f).clamp())
        assertTrue(t.accepts("000123"));assertFalse(t.accepts("OO0123"));assertFalse(t.accepts("01234"))
    }
}
