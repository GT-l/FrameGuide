package com.frameguide

import org.junit.Assert.*
import org.junit.Test

class SensorTest {
    @Test fun toneValidatesRecipeAndAppliesOriginalLutOnlyOnce() {
        val source = Grade(CubeLut.preset("film"),.6f)
        assertSame(source,DevelopInput(source,Develop()).render())
        assertThrows(IllegalArgumentException::class.java) { Develop(tint=Float.NaN) }
        val adjusted = checkNotNull(DevelopInput(source,Develop(brightness=.25f)).render())
        assertEquals(1f,adjusted.strength)
        val input = 0xff808080.toInt()
        val expected = source.lut.color(input,.6f)
        val actual = adjusted.lut.color(input,1f)
        for (shift in listOf(0,8,16)) assertEquals(((expected ushr shift and 255)+16).coerceAtMost(255).toFloat(),
            (actual ushr shift and 255).toFloat(),2f)
    }

    @Test fun meterNeverInventsMissingValues() {
        assertEquals("",SensorValues().measuredLabel())
        assertEquals("ISO 200 · 1/125 s · ƒ/1.8",SensorValues(200,8000000,aperture = 1.8f).measuredLabel())
    }

    @Test fun constrainsPairedExposureAndDropsUnavailableOptions() {
        val lens = SensorLimits(64..6400,10000L..30000000L,4f,listOf(1.8f),listOf(3),2500..8000)
        val v = SensorValues(9000,1,7f,1.8f,3,9000)
        assertEquals(SensorValues(6400,10000,4f,null,null,8000),v.constrained(lens))
        assertEquals(SensorValues(),v.constrained(SensorLimits()))
        assertEquals(100,SensorValues(ns = 50000).constrained(lens).iso)
        assertEquals(1.8f,v.constrained(lens.copy(apertures = listOf(1.8f,2.4f))).aperture)
    }

    @Test fun quietUntilStableAndClearsOnCropChange() {
        val q = SceneRequest(FrameGeometry(),Framing.THIRD,false,false,1f,2f)
        val advisor = LandscapeCoach()
        assertEquals("",advisor.suggest(IntArray(768),q))
        val horizon = IntArray(768) { if (it/32 >= 11) 0x999999 else 0x202020 }
        val hint = advisor.suggest(horizon,q)
        assertTrue(hint.contains("水平边缘"))
        repeat(3) { assertEquals("",advisor.stable(q,hint,it*300L)) }
        assertEquals(hint,advisor.stable(q,hint,900))
        assertEquals("",advisor.stable(q.copy(frame = FrameGeometry(1f)),hint,1200))
        assertEquals("",advisor.suggest(horizon,q.copy(grid = Framing.FREE)))
    }
}
