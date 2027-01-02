package com.frameguide

import android.graphics.Bitmap
import android.hardware.camera2.CaptureResult as F
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config
import java.io.File

class FocusTest {
    @Test fun onlySensorEvidenceCanAssertEachLock() {
        val af = F.CONTROL_AF_STATE_FOCUSED_LOCKED
        val ae = F.CONTROL_AE_STATE_LOCKED
        assertEquals(LockState(),confirmedLocks(true,true,null,null,null))
        assertEquals(LockState(),confirmedLocks(true,true,F.CONTROL_AF_STATE_PASSIVE_FOCUSED,ae,false))
        assertEquals(LockState(false,true),confirmedLocks(true,true,F.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED,ae,true))
        assertEquals(LockState(true,false),confirmedLocks(true,true,af,F.CONTROL_AE_STATE_CONVERGED,true))
        assertEquals(LockState(true,true),confirmedLocks(true,true,af,ae,true))
        assertEquals(LockState(),confirmedLocks(false,false,af,ae,true))
    }

    @Test fun staleLockAndUnsupportedLensCannotShowConfirmation() {
        val rig = CameraRig()
        var cancellations = 0
        fun bind(lens: String, limits: RigLimits) = rig.attach(limits,{},{},{},{_,_->true},lens) { cancellations++ }
        val back = bind("back",RigLimits(false,-6..6,.333f,true,true,true))
        rig.focus(.2f,.3f,true)
        val previous = checkNotNull(rig.focusMark)
        rig.focus(.2f,.3f,true)
        rig.settleLock(previous,LockState(true,true))
        assertFalse(rig.locks.any)
        rig.settleLock(checkNotNull(rig.focusMark),LockState(true,true))
        rig.dismissFocus(checkNotNull(rig.focusMark))
        assertTrue(rig.holding)
        rig.adjustEv(2)
        assertFalse(rig.holding)
        assertEquals(2,rig.ev)
        assertTrue(cancellations > 0)
        back()
        val front = bind("front",RigLimits(canMeter=true,canLockAe=true))
        rig.focus(.4f,.6f,true)
        rig.settleLock(checkNotNull(rig.focusMark),LockState(false,true))
        assertEquals("仅曝光锁定",rig.locks.label)
        assertEquals(0,rig.ev)
        rig.lostLock(LockState())
        assertNull(rig.focusMark)
        front()
        bind("fixed",RigLimits())
        rig.focus(.5f,.5f,true)
        assertNull(rig.focusMark)
        assertFalse(rig.canAdjust)
    }

    @Test fun evUsesLensStepsAndClampsBothEnds() {
        assertEquals(7,evDrag(2,-50f,100f,-3..7))
        assertEquals(-3,evDrag(1,99f,100f,-3..7))
        assertEquals(0,evDrag(0,500f,100f,0..0))
    }
}

class FocusUiTest : FinderFixture() {
    @Test @Config(qualifiers="zh-rCN-w390dp-h844dp-port-xhdpi")
    fun portrait() = exercise("photo",false,false)

    @Test @Config(qualifiers="zh-rCN-w640dp-h320dp-land-xhdpi")
    fun landscape() = exercise("scenery",true,false)

    @Test @Config(qualifiers="zh-rCN-w320dp-h568dp-port-xhdpi")
    fun smallVideo() = exercise("video",false,true)

    @Test @Config(qualifiers="zh-rCN-w320dp-h568dp-port-xhdpi")
    fun largeText() = exercise("large",false,false)

    private fun exercise(name: String, wide: Boolean, video: Boolean) = isolated { activity ->
        val studio = Studio().apply { ready = true }
        if (wide) studio.chooseGuide(GuideChoice.SCENERY)
        val geometry = FrameGeometry(if (video) null else 1f,.25f)
        studio.configure(Shot(geometry,PhotoOutput.CROP))
        val rig = CameraRig()
        var calls = 0
        var filters by mutableStateOf(true)
        val applied = mutableListOf<Int>()
        val release = rig.attach(RigLimits(false,-6..6,1f/3,true,true,true),{},{},{applied.add(it)},{_,_ ->
            calls++
            val mark = checkNotNull(rig.focusMark)
            if (mark.hold) rig.settleLock(mark,LockState(true,true)) else rig.focusSettled(mark,true)
            true
        })
        val zoom = studio.zoom
        zoom.attach(ZoomRange(1f,4f),1f,24f) { _,done -> done(true) }
        activity.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
                androidx.compose.ui.unit.Density(density.density,if (name=="large") 1.65f else 1f)) {
            MaterialTheme(colorScheme=cameraColors,typography=cameraType) {
                CameraLayout(wide,tools={
                    SymbolButton(Mark.GRID,"参考线") {}
                    SymbolButton(Mark.PALETTE,"色彩") {}
                    SymbolButton(Mark.SETTINGS,"设置") {}
                },finder={
                    Box(Modifier.aspectRatio(if (video) 9f/16 else if (wide) 4f/3 else .75f)
                        .testTag("preview").dismissFilters(filters) { filters=false }.onSizeChanged { studio.viewport=it }) {
                        Canvas(Modifier.fillMaxSize()) {
                            drawRect(Brush.verticalGradient(listOf(Color(0xff244558),Color(0xffa57757),Color(0xff232832))))
                            drawCircle(Color(0xffedd7ba),size.minDimension*.17f,Offset(size.width*.42f,size.height*.46f))
                        }
                        FrameShade(geometry,FrameSettings().mask)
                        val state = studio.takeUnless { video }
                        Box(Modifier.insideFrame(geometry).testTag("touch")
                            .finderGesture(zoom,state,if (filters) null else rig)) {
                            if (!video) Overlay(studio,null)
                        }
                        if (!filters) FocusIndicator(rig,state)
                    }
                },hints={},tray={ ZoomBar(zoom) },modes={
                    ModeKey("照片",!video && !wide,true){}
                    ModeKey("景物",wide,true){}
                    ModeKey("视频",video,true){}
                },dock={
                    RecentButton(null,false){}
                    CaptureButton(true,if (video) "开始录像" else "拍照",video=video){}
                    DockShortcut("切前置",Mark.FLIP,true){}
                })
            }
        }
        }
        val finder = ui.onNodeWithTag("touch")
        val preview = ui.onNodeWithTag("preview").fetchSemanticsNode().boundsInRoot
        val area = finder.fetchSemanticsNode().boundsInRoot
        finder.performTouchInput { click() }
        ui.waitForIdle()
        assertFalse(filters)
        assertEquals(0,calls)
        finder.performTouchInput { click() }
        ui.waitForIdle()
        assertEquals((area.center.x-preview.left)/preview.width,rig.focusMark!!.x,.01f)
        assertEquals((area.center.y-preview.top)/preview.height,rig.focusMark!!.y,.01f)
        finder.performTouchInput { longClick() }
        ui.mainClock.advanceTimeBy(5200)
        assertTrue(rig.holding)
        fun screenshot(stage: String) {
            ui.waitForIdle()
            ui.runOnUiThread {
                val view = activity.window.decorView
                val bitmap = Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
                view.draw(android.graphics.Canvas(bitmap))
                val dir = File("build/reports/focus").apply { mkdirs() }
                File(dir,"$name-$stage.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
                bitmap.recycle()
            }
        }
        button("解锁").assertIsDisplayed()
        val unlock = button("解锁").fetchSemanticsNode().boundsInRoot
        assertTrue(unlock.left >= preview.left-1f && unlock.right <= preview.right+1f)
        screenshot("lock")
        val sun = button("拖动调节曝光")
        sun.performTouchInput { swipe(center,center.copy(y=height*.22f)) }
        ui.waitForIdle()
        assertTrue(applied.last() > 0)
        assertFalse(rig.holding)
        screenshot("ev")
        button("归零").performClick()
        assertEquals(0,rig.ev)
        finder.performTouchInput { longClick() }
        button("解锁").performClick()
        assertFalse(rig.holding)
        val before = calls
        finder.performTouchInput {
            down(0,center*0.8f)
            down(1,center*1.2f)
            updatePointerTo(0,center*0.6f)
            updatePointerTo(1,center*1.4f)
            move()
            up(1)
            up(0)
        }
        assertEquals(before,calls)
        assertTrue(zoom.ratio>1f)
        assertEquals(preview,ui.onNodeWithTag("preview").fetchSemanticsNode().boundsInRoot)
        release()
    }
}
