package com.frameguide

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class ReadinessTest {
    private val person = preset(false).joints
    private fun finder() = Studio().apply {
        ready = true
        chooseGuide(GuideChoice.PORTRAIT); framing = Framing.CENTER
        viewport = IntSize(300,400)
    }
    private fun settle(s: Studio) {
        for (time in 0L..600L step 100L) s.updateAt(person,time)
    }

    @Test fun holdThenShowManualShutterWithoutArmingCountdown() {
        val s = finder()
        s.updateAt(person,0)
        assertEquals(CapturePhase.HOLD, s.phase)
        s.updateAt(person,300)
        assertEquals(.5f, s.progress)
        s.updateAt(person,599)
        assertFalse(s.canShootNow)
        s.updateAt(person,600)
        assertTrue(s.canShootNow)
        assertNull(s.countdown)
        assertEquals(0,s.seconds)
        s.updateAt(emptyList(),650)
        assertEquals(CapturePhase.ADJUST,s.phase)
    }

    @Test fun movementWithinToleranceOrDroppedFramesRequireNewHold() {
        val s = finder()
        settle(s)
        val moved = person.map { it.copy(x=it.x+.04f) }
        s.updateAt(moved,700)
        assertEquals(CapturePhase.HOLD,s.phase)
        s.updateAt(moved,1200)
        assertEquals(0f,s.progress)
        s.updateAt(moved.map { it.copy(x=it.x+.1f) },1300)
        assertEquals(CapturePhase.ADJUST,s.phase)
    }

    @Test fun changingCropDisarmsAndResetsLockedScene() {
        val s = finder()
        settle(s)
        s.seconds = 3
        s.lock(true)
        s.configure(Shot(FrameGeometry(1f), PhotoOutput.BOTH))
        assertEquals(IntSize(300,300),s.box)
        assertFalse(s.locked)
        assertFalse(s.canShootNow)
        assertEquals(0,s.seconds)
        assertTrue(s.current.isEmpty())
    }

    @Test fun errorDialogAndManualModeNeverGiveFalseReady() {
        val s = finder()
        s.error = "无法分析"
        settle(s)
        assertFalse(s.canShootNow)
        s.error = ""
        s.menu = Menu.TOOLS
        settle(s)
        assertFalse(s.canShootNow)
        s.menu = null
        s.framing = Framing.FREE
        settle(s)
        assertEquals(CapturePhase.ADJUST,s.phase)
    }

    @Test fun lockedSceneUsesAlignmentInsteadOfHumanPose() {
        val s = finder()
        s.select(Mode.SCENE)
        s.lock(true)
        s.scene = Alignment(null,"已对齐",listOf(Joint(0f,0f)),matched=true)
        for (time in 0L..600L step 100L) s.updateAt(emptyList(),time)
        assertTrue(s.canShootNow)
        s.scene = null
        s.updateAt(emptyList(),700)
        assertFalse(s.canShootNow)
    }
}
