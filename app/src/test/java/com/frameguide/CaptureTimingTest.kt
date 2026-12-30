package com.frameguide

import org.junit.Assert.*
import org.junit.Test

class CaptureTimingTest {
    @Test fun firstExposureAndJpegAreKeptAndMissingCallbacksStayBlank() {
        var t = 91L
        val timing = CaptureTiming(true,false) { t }
        t += 12
        timing.exposure()
        t += 45
        timing.exposure()
        timing.jpeg()
        t += 300
        timing.published()
        t += 10
        assertEquals("true,false,12,57,357,367",timing.finish())
        assertNull(timing.finish())
        val failed = CaptureTiming(false,true) { t }
        t += 7
        assertEquals("false,true,,,,7",failed.finish())
    }

    @Test fun exportIsBoundedAndClearable() {
        val log = CaptureLog()
        repeat(120) { log.record(it.toString()) }
        assertEquals(100,log.count)
        assertEquals("20",log.csv().lines()[1])
        log.clear()
        assertEquals(0,log.count)
        assertEquals(1,log.csv().trimEnd().lines().size)
    }
}
