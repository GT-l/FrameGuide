package com.frameguide

import android.util.Range
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class VideoRateTest {
    private val requested = ClipSpec(ClipQuality.UHD, fps = 60, audio = true)

    @Test fun onlyAdvertisedSessionRatesAllowHighFrameRateTargets() {
        assertTrue(requested.acceptsSessionRates { setOf(Range(60, 60)) })
        assertFalse(requested.acceptsSessionRates { setOf(Range(15, 30), Range(120, 120)) })
        assertFalse(requested.acceptsSessionRates { emptySet() })
    }

    @Test fun missingHighRateDataKeepsQualityAndAudioWithStandardRate() {
        val chosen = requested.attempts(mic = true).first { it.acceptsSessionRates { emptySet() } }
        assertEquals(requested.copy(fps = 30), chosen)
        assertTrue(chosen.acceptsSessionRates { error("普通帧率无需额外查询会话") })
        assertEquals("帧率未知", measuredRate(null, 1000))
    }

    @Test fun uhd120TriesSixtyBeforeThirtyAndPreservesOtherRequests() {
        val spec = requested.copy(fps = 120,stabilization = true,boost = 2.4f)
        val plans = spec.attempts(true)
        assertEquals(18,plans.distinct().size)
        for ((index,quality) in listOf(ClipQuality.UHD,ClipQuality.FHD,ClipQuality.HD).withIndex()) {
            val group = plans.drop(index*6).take(6)
            assertEquals(listOf(120,120,60,60,30,30),group.map { it.fps })
            group.forEachIndexed { i,plan ->
                assertEquals(spec.copy(quality = quality, fps = plan.fps, stabilization = i%2 == 0),plan)
            }
        }
        assertEquals(spec.copy(fps = 60,stabilization = false),plans.first { plan ->
            !plan.stabilization && plan.acceptsSessionRates { setOf(Range(30,60)) }
        })
        assertTrue(spec.attempts(false).none { it.audio })
        assertTrue(requested.attempts(true).none { it.fps > 60 })
        assertEquals("会话未报告帧率",spec.rateIssue { emptySet() })
        assertEquals("会话帧率查询失败",spec.rateIssue { error("driver") })
        assertTrue(spec.rateIssue { setOf(Range(30,60)) }!!.contains("30–60"))
    }

    @Test fun physicalRequestNeverMigratesToAnotherLogicalParent() {
        val options = listOf("","L:3","P:3:2").map { LensOption(it,it) }
        assertEquals(VideoLens("0",null),videoLens("0",options,""))
        assertEquals(VideoLens("3",null),videoLens("0",options,"L:3"))
        assertEquals(VideoLens("3","2"),videoLens("0",options,"P:3:2"))
        assertNull(videoLens("0",options,"P:0:2"))
        assertNull(videoLens("1",emptyList(),"P:3:2"))
    }

    @Test fun lateInspectionAfterLensSwitchDoesNotOverwriteNewerRecording() {
        val history = VideoHistory()
        val first = history.begin()
        val second = history.begin()
        history.update(second,"second","60fps")
        history.update(first,"first","30fps")
        assertEquals("second",history.detail)
        assertEquals("60fps",history.summary)
        history.begin()
        assertEquals("",history.summary)
    }

    @Test fun boundedPresentationSamplesAllowReorderingButFlagGapsAndDuplicateTimes() {
        for (target in listOf(30,60,120)) {
            val times = List(120) { it*1_000_000L/target }
            val sample = cadence(times.chunked(4).flatMap { it.reversed() })!!
            assertEquals(target.toDouble(),sample.fps,0.001)
            assertFalse(sample.warning(target))
            assertTrue(sample.warning(target*2))
            assertTrue(cadence(times + times[3])!!.warning(target))
            assertTrue(cadence(times.take(20)+times.drop(23))!!.warning(target))
        }
        assertNull(cadence(listOf(0L,1L)))
        assertNull(cadence(List(120) { 0L }))
        assertEquals(listOf(0L),samplePositions(2_000_000L))
        assertEquals(listOf(0L,600_000_000L,1_196_000_000L),samplePositions(1_200_000_000L))
    }
}
