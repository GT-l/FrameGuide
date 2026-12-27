package com.frameguide

import org.junit.Assert.*
import org.junit.Test

class SamplingTest {
    @Test fun limitsLoadAndRecoversGradually() {
        val s = Sampling()
        assertTrue(s.allow(0,0))
        assertFalse(s.allow(40,0))
        assertTrue(s.allow(60,0))
        repeat(5) { s.record(120) }
        assertEquals(384,s.limit(0))
        repeat(59) { s.record(40) }
        assertEquals(384,s.limit(0))
        s.record(40)
        assertEquals(640,s.limit(0))
        assertEquals(384,s.limit(3))
        assertTrue(s.allow(150,3))
        assertFalse(s.allow(300,3))
        assertTrue(s.allow(330,3))
    }

    @Test fun boundedCsvAndClear() {
        val log = PerformanceLog()
        repeat(601) { log.record(Mode.FRAME,false,640,480,2000,25.0 to 10.0,90,it,0,AnalysisTotals()) }
        assertEquals(600, log.count)
        assertEquals(601, log.csv().trim().lines().size)
        assertTrue(log.csv().trim().lines().last().endsWith(",600,0,0,0,0,0,0"))
        log.clear()
        assertEquals(0, log.count)
        assertEquals(1, log.csv().trim().lines().size)
    }
    @Test fun separatesWorkFromInferenceAndCountsAppSkips() {
        val stats = FrameStats()
        stats.analysis(158,true,AnalysisCost(140,123,2))
        stats.analysis(550,false,AnalysisCost(135,117,1))
        assertEquals(AnalysisTotals(2,3,1,275,240),stats.totals)
        assertEquals(.5,stats.rates(2000).second,0.0)
        val log = PerformanceLog()
        log.record(Mode.FRAME,false,640,480,2000,stats.rates(2000),stats.percentile(),210,0,stats.totals)
        stats.report(2000)
        assertEquals(AnalysisTotals(),stats.totals)
        assertTrue(log.csv().trim().lines().last().endsWith(",2,3,1,275,240"))
    }

    @Test fun portraitUsesReciprocalRatio() {
        assertEquals(.75f, PhotoRatio.STANDARD.aspect(false))
        assertEquals(16f/9, PhotoRatio.WIDE.aspect(true))
        assertNull(PhotoRatio.FILL.aspect(false))
    }
}
