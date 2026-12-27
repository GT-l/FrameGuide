package com.frameguide

import org.junit.Assert.*
import org.junit.Test

class GuideTest {
    private val pose = preset(false).joints
    private val sample = Template(1, 2, List(33) { Joint(.25f, .5f) })
    @Test fun empty() = assertFalse(coach(pose, emptyList(), 1f, null).aligned)
    @Test fun aligned() = assertTrue(coach(pose, pose, 1f, null).text.contains("对齐"))
    @Test fun hidden() = assertTrue(coach(pose, pose.map { it.copy(confidence=.1f) },
        1f, null).text.contains("露出"))
    @Test fun narrow() = assertEquals(.375f, sample.projectTo(1,1,false).first[0].x)
    @Test fun mirrored() = assertEquals(.75f, sample.copy(place = Placement(mirror=true))
        .projectTo(1,2,false).first[0].x)
    @Test fun movement() {
        val live = pose.toMutableList()
        live[15] = live[15].copy(x=.98f)
        assertTrue(coach(pose, live, 1f, null).text.contains("向左"))
    }
    @Test fun p95IncludesExpiredFramesAndUsesBoundedWindow() {
        val stats = FrameStats()
        assertNull(stats.percentile())
        repeat(120) { stats.analysis(900, false, AnalysisCost(800,700,0)) }
        repeat(120) { stats.analysis(it+1L, true, AnalysisCost(it+1L,it.toLong(),0)) }
        assertEquals(114L, stats.percentile())
        repeat(7) { stats.analysis(600, false, AnalysisCost(600,400,0)) }
        assertEquals(600L, stats.percentile())
        assertTrue(stats.report(2000).contains("60.00 FPS"))
        assertTrue(stats.report(2000).contains("分析 0.00 FPS"))
    }
}
