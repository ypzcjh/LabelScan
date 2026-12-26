package com.example.labelscan.pro
import org.junit.Assert.*
import org.junit.Test

class RulesTest {
    @Test fun singleExampleIsNotAnIdentifier(){
        val t=PlateTemplate.defaults().copy(numbers="A0000000000001")
        assertTrue(t.matches("B0123456789123",true))
        assertFalse(t.matches("号B0123456789123",true))
        assertFalse(t.matches("B012345678912Z",true))
        assertFalse(t.matches("0123456789123",true))
    }
    @Test fun variants(){
        val models="ABC-XY25，ABC-XY1000\nABC-XY40"
        assertTrue(Rules.fits("ABC-XY200",models,1))
        assertFalse(Rules.fits("ABC-XY200",models,0))
        assertFalse(Rules.fits("ABD-XY25",models,0))
        assertTrue(Rules.fits("ABC-XY2",models,2))
        assertEquals("AAA-AA99",Rules.shape("ABC-XY25"))
    }
    @Test fun mixedSerialSchemes(){
        val t=PlateTemplate.defaults().copy(numbers="X00001,00000000")
        assertTrue(t.matches("00000009",true));assertTrue(t.matches("Z00009",true))
        assertFalse(t.matches("000009",true));assertFalse(t.matches("X0000O",true))
    }
}
