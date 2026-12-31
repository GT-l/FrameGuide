package com.frameguide

import org.junit.Assert.*
import org.junit.Test

class SensorTest {
    @Test fun toneValidatesRecipeAndAppliesOriginalLutOnlyOnce() {
        val source = Grade(CubeLut.preset("film"),.6f)
        assertThrows(IllegalArgumentException::class.java) { Develop(tint=Float.NaN) }
        val adjusted = source.copy(tone = Develop(brightness=.25f))
        assertSame(source.lut,adjusted.lut)
        val input = 0xff808080.toInt()
        val expected = source.lut.color(input,.6f)
        val actual = intArrayOf(input).also { ExportColors(adjusted.lut,adjusted.strength,adjusted.tone).map(it,1) }.single()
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

    @Test fun contradictoryHorizonWithdrawsOldDirectionImmediately() {
        val coach = LandscapeCoach()
        val q = SceneRequest(FrameGeometry(),Framing.THIRD,false,false,1f,3f)
        fun horizon(row: Int) = coach.suggest(IntArray(768) {
            if (it/32 >= row) 0xaaaaaa else 0x222222
        },q)
        val up = horizon(4)
        val down = horizon(11)
        assertTrue(up.contains("抬高") && down.contains("向下"))
        repeat(4) { coach.stable(q,up,it*300L) }
        assertEquals("",coach.stable(q,down,1200))
        for (t in 1500L..3300L step 300L) assertEquals("",coach.stable(q,down,t))
        assertEquals(down,coach.stable(q,down,3400))
    }

    @Test fun samplesSeparatedByLongGapsCannotVoteTogether() {
        val q = SceneRequest(FrameGeometry(),Framing.THIRD,false,false,1f,2f)
        val coach = LandscapeCoach()
        repeat(4) { assertEquals("",coach.stable(q,"建议",it*2000L)) }
    }

    @Test fun unavailableMagnificationCannotBeRescuedByUnrelatedPhysicalLens() {
        val q = SceneRequest(FrameGeometry(),Framing.THIRD,false,false,1f,1f,
            baseMm=24f,lenses=listOf(LensOption("P:9:2","",48f)))
        assertNull(q.longer(2f))
    }
}
