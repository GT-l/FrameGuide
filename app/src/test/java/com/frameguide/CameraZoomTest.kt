package com.frameguide

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class CameraZoomTest {
    @Test fun presetsReflectActualBoundsAndDialReachesBothEnds() {
        assertEquals(listOf(.6f,1f,2f,3f,5f), ZoomRange(.6f,30f).presets)
        assertEquals(listOf(1f,1.5f), ZoomRange(1f,1.5f).presets)
        assertEquals(listOf(1f,2f,3f,4f), ZoomRange(1f,4f).presets)
        assertEquals(listOf(1f), ZoomRange(1f,1f).presets)
        assertEquals("0.63",.625f.zoomLabel())
        val bounds = ZoomRange(.5f,100f)
        for (x in listOf(.5f,.75f,1f,2.3f,26f,99f,100f))
            assertEquals(x,bounds.at(bounds.fraction(x)),.0001f)
        assertEquals(.5f,bounds.at(-2f))
        assertEquals(100f,bounds.at(2f))
    }

    @Test fun presetTransitionIsMonotonicAndHasExactEndpointsAcrossRefreshRates() {
        for ((from,to) in listOf(.6f to 5f,5f to 1f,1f to 2f,2f to .6f)) {
            val transition = ZoomTransition(from,to)
            for (hz in listOf(60,90,120)) {
                val count = (transition.durationMs*hz/1000)+1
                val values = (0..count).map { transition.valueAt(it.toFloat()/count) }
                assertEquals(from,values.first())
                assertEquals(to,values.last())
                assertTrue(values.zipWithNext().all { (a,b) -> if (from < to) a <= b else a >= b })
                assertEquals(transition.durationMs/33+1,values.distinct().size)
            }
        }
    }

    @Test fun lastRequestWinsEvenWhenOldSessionCompletesLate() {
        val zoom = CameraZoom()
        val callbacks = mutableListOf<(Boolean) -> Unit>()
        val close = zoom.attach(ZoomRange(.5f,8f),1f,null) { _,done -> callbacks.add(done) }
        zoom.set(2f)
        zoom.set(3f)
        callbacks[0](false)
        assertTrue(zoom.pending)
        assertEquals(3f,zoom.ratio)
        val applied = mutableListOf<Float>()
        val closeVideo = zoom.attach(ZoomRange(1f,5f),1f,null) { x,done -> applied.add(x); done(true) }
        close()
        callbacks[1](false)
        assertFalse(zoom.pending)
        assertEquals(3f,zoom.ratio)
        zoom.set(7f)
        assertEquals(listOf(3f,5f),applied)
        closeVideo()
        zoom.set(2f)
        assertFalse(zoom.available)
        assertEquals(5f,zoom.ratio)
    }

    @Test fun failedRequestRollsBackAndFixedCameraHidesControls() {
        val warnings = mutableListOf<String>()
        val zoom = CameraZoom(message = { warnings.add(it) })
        zoom.restore(7f)
        zoom.attach(ZoomRange(1f,4f),1f,null) { value,done ->
            if (value == 3f) error("closed")
            done(value == 4f)
        }
        assertEquals(4f,zoom.ratio)
        zoom.set(Float.NaN)
        zoom.set(2f)
        assertEquals(4f,zoom.ratio)
        zoom.set(3f)
        assertFalse(zoom.pending)
        assertEquals(4f,zoom.ratio)
        assertEquals(3,warnings.size)
        zoom.attach(ZoomRange(1f,1f),1f,null) { _,_ -> fail() }
        assertFalse(zoom.available)
        assertEquals(1f,zoom.ratio)
    }

    @Test fun zoomInvalidatesCaptureAndLockWithoutChangingTemplate() {
        val s = Studio()
        s.load(preset(false),null)
        val template = s.template
        s.lock(true)
        s.seconds = 3
        s.countdown = 2
        s.current = template!!.joints
        s.zoom.attach(ZoomRange(1f,10f),1f,null) { _,done -> done(true) }
        s.zoom.set(2f)
        assertEquals(0,s.seconds)
        assertNull(s.countdown)
        assertFalse(s.locked)
        assertTrue(s.current.isEmpty())
        assertSame(template,s.template)
        s.front = true
        assertEquals(1f,s.zoom.ratio)
        s.front = false
        assertEquals(2f,s.zoom.ratio)
    }

    @Test fun equivalentAndCalibratedAngleUseDifferentBases() {
        assertNull(equivalentMm(Float.NaN,6f,4f))
        assertNull(equivalentMm(6f,0f,4f))
        assertEquals(24f,equivalentMm(4f,6f,4f)!!,.001f)
        val phone = PhoneCalibration(90.0,false)
        val viewport = IntSize(1080,1440)
        val crop = FrameGeometry().box(1080,1440)
        assertEquals(53.1301,phone.effectiveDegrees(phone.widthScale(viewport,crop,false,2f)),.001)
        assertEquals(90.0,phone.degrees,.001)
    }
}
