package com.frameguide

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class CameraRigTest {
    private val flashes = mutableListOf<Int>()
    private val torches = mutableListOf<Boolean>()
    private val evs = mutableListOf<Int>()
    private val focuses = mutableListOf<Pair<Float,Float>>()
    private val messages = mutableListOf<String>()

    private fun attach(rig: CameraRig, limits: RigLimits, focusResult: Boolean = true): () -> Unit =
        rig.attach(limits, { flashes += it }, { torches += it }, { evs += it }, { x, y ->
            focuses += x to y
            focusResult
        })

    @Test fun lensSwitchResetsEvBeforeFirstRequestButRebindingKeepsIt() {
        val rig = CameraRig()
        fun bind(id: String, range: IntRange, step: Float) =
            rig.attach(RigLimits(evRange = range, evStep = step), {}, {}, { evs += it }, { _, _ -> true }, id)

        val rear = bind("rear", -6..6, .5f)
        rig.adjustEv(4)
        rear()
        evs.clear()
        bind("rear", -3..3, .5f).invoke()
        assertEquals(listOf(3), evs)
        evs.clear()
        val tele = bind("tele", -6..6, 1f/3)
        assertEquals(listOf(0), evs)
        rig.adjustEv(-2)
        tele()
        evs.clear()
        val front = bind("front", -3..3, .5f)
        assertEquals(listOf(0), evs)
        rig.adjustEv(1)
        rig.pro.reset()
        assertEquals(0, rig.ev)
        front()
        evs.clear()
        bind("front", 0..0, 0f).invoke()
        assertFalse(rig.evSupported)
        assertEquals(listOf(0), evs)
    }

    @Test fun attachPushesCurrentStateAndDetachStopsUpdates() {
        val rig = CameraRig(message = { messages += it })
        val detach = attach(rig, RigLimits(true, -2..2, .5f, true))
        assertEquals(listOf(FlashChoice.OFF.mode), flashes)
        assertEquals(listOf(0), evs)
        rig.chooseFlash(FlashChoice.AUTO)
        rig.adjustEv(2)
        detach()
        // 解绑后不再向旧会话下发任何指令。
        rig.chooseFlash(FlashChoice.ON)
        rig.adjustEv(-1)
        assertEquals(listOf(FlashChoice.OFF.mode, FlashChoice.AUTO.mode), flashes)
        assertEquals(listOf(0, 2), evs)
        // 重新绑定时把当前状态整组推给新会话。
        attach(rig, RigLimits(true, -2..2, .5f, true))
        assertEquals(listOf(FlashChoice.OFF.mode, FlashChoice.AUTO.mode, FlashChoice.ON.mode), flashes)
        assertEquals(listOf(0, 2, -1), evs)
    }

    @Test fun lensWithoutFlashRejectsFlashAndTorch() {
        val rig = CameraRig(message = { messages += it })
        attach(rig, RigLimits(false, 0..0, 0f, false))
        rig.chooseFlash(FlashChoice.ON)
        rig.switchTorch(true)
        assertEquals(FlashChoice.OFF, rig.flash)
        assertFalse(rig.torch)
        assertEquals(2, messages.size)
        assertTrue(flashes.isEmpty() && torches.isEmpty())
    }

    @Test fun exposureClampsToRangeAndReportsLabel() {
        val rig = CameraRig()
        attach(rig, RigLimits(true, -2..2, .5f, true))
        rig.adjustEv(9)
        assertEquals(2, rig.ev)
        rig.adjustEv(-9)
        assertEquals(-2, rig.ev)
        assertEquals("-1.0 EV", rig.evLabel)
        assertTrue(rig.evSupported)
        assertTrue(rig.adjusted)
    }

    @Test fun unsupportedExposureAndFocusAreReported() {
        val rig = CameraRig(message = { messages += it })
        attach(rig, RigLimits(true, 0..0, 0f, false))
        assertFalse(rig.evSupported)
        assertEquals("自动曝光", rig.evLabel)
        rig.focus(.5f, .5f)
        assertFalse(rig.focusing)
        assertTrue(focuses.isEmpty())
        assertEquals(1, messages.size)
    }

    @Test fun focusMarksBusyUntilSettled() {
        val rig = CameraRig()
        attach(rig, RigLimits(true, 0..0, 0f, true))
        rig.focus(2f, -1f)
        assertTrue(rig.focusing)
        assertEquals(listOf(1f to 0f), focuses)
        rig.focusSettled()
        assertFalse(rig.focusing)
        attach(rig, RigLimits(true, 0..0, 0f, true), focusResult = false)
        rig.focus(.25f, .75f)
        assertFalse(rig.focusing)
    }
}
