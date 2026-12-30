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
}
