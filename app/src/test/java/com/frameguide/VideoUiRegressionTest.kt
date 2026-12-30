package com.frameguide

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w568dp-h320dp-land")
class VideoUiRegressionTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun compareHasSwitchStateAndRestoresOnTouchReleaseAndDisposal() {
        val shown = mutableStateOf(true)
        lateinit var colors: ColorState
        show(content = {
            val context = LocalContext.current
            val scope = rememberCoroutineScope()
            val create: () -> ColorState = { ColorState(context,scope) {} }
            val color = remember(context, scope, calculation = create)
            androidx.compose.runtime.SideEffect { colors = color }
            if (shown.value) CompareOriginal(color)
        }) {
            val control = ui.onNodeWithContentDescription("原色对比")
            control.assertIsOff().performSemanticsAction(SemanticsActions.OnClick) { it() }
            control.assertIsOn().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
                "已开启，正在显示原色，结束后可拍摄"))
            control.performSemanticsAction(SemanticsActions.OnClick) { it() }
            control.assertIsOff().performTouchInput { down(center) }
            ui.runOnIdle { assertTrue(colors.comparing) }
            control.performTouchInput { up() }
            ui.runOnIdle { assertFalse(colors.comparing) }
            control.performSemanticsAction(SemanticsActions.OnClick) { it() }
            ui.runOnIdle { assertTrue(colors.comparing); shown.value = false }
            ui.runOnIdle { assertFalse(colors.comparing) }
        }
    }

    @Test fun shortFinderSeparatesCountdownAndCancelFromScrollableTray() {
        val studio = Studio().apply { ready = true; seconds = 3; countdown = 2 }
        show(content = {
            Box(Modifier.size(310.dp,208.dp)) {
                FinderArea(Modifier.fillMaxSize(),54.dp,{}, { Guidance(studio,"请让人物进入画面") },
                    controls = {
                        AnimatedTray(ToolTray.CAMERA) {
                            repeat(9) { Text("参数 $it",Modifier.heightIn(min = 48.dp)) }
                        }
                    },minToolSpace = 112.dp)
            }
        }) { density ->
            val status = ui.onNodeWithContentDescription("倒计时 2 秒").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val cancel = ui.onNodeWithText("取消自动拍摄").assertIsDisplayed()
            val action = cancel.fetchSemanticsNode().boundsInRoot
            val tools = ui.onNodeWithText("参数 0").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(status.bottom <= action.top && action.bottom <= tools.top)
            assertTrue(action.height >= 48*density-1)
            cancel.performClick()
            ui.runOnIdle { assertNull(studio.countdown); assertEquals(0,studio.seconds) }
        }
    }

    @Test fun referenceDetailSwitchLeavesTemplateAndOpacityIntact() {
        val detail = ReferenceDetails(hands = listOf(listOf(Joint(.3f,.5f),Joint(.4f,.6f))))
        val original = preset(false).copy(details = detail)
        val studio = Studio().apply { load(original,null) }
        show(content = { PoseAdjustments(studio) {} }) {
            val toggle = ui.onNodeWithContentDescription("显示手部与面部细节")
            toggle.assertIsOn().performClick()
            toggle.assertIsOff()
            ui.runOnIdle { assertFalse(studio.showReferenceDetails); assertSame(original,studio.template) }
            toggle.performClick()
            ui.runOnIdle { assertTrue(studio.showReferenceDetails); assertSame(original,studio.template) }
        }
    }

    @Test fun loadingAndComparisonBlockOnlyStart() {
        for (loading in listOf(true,false)) for (comparing in listOf(true,false)) {
            val reason = videoColorWarning(loading,comparing)
            assertEquals(loading || comparing,!reason.isNullOrBlank())
            assertEquals(!loading && !comparing,canUseRecorder(ClipPhase.IDLE,true,false,reason))
            assertFalse(canUseRecorder(ClipPhase.IDLE,false,false,reason))
            assertFalse(canUseRecorder(ClipPhase.IDLE,true,true,reason))
            assertTrue(canUseRecorder(ClipPhase.STARTING,false,true,reason))
            assertTrue(canUseRecorder(ClipPhase.RECORDING,false,true,reason))
            assertFalse(canUseRecorder(ClipPhase.FINISHING,true,false,reason))
        }
    }

    @Test fun recordingLocksOriginalPassthroughAndGradedOutput() {
        val film = VideoLook(Grade(CubeLut.preset("film"),.42f),"胶片")
        val original = VideoLook(null,"原色")
        val clear = VideoLook(Grade(CubeLut.preset("clear"),0f),"原色")
        val lock = RecordingLook()
        for (initial in listOf(original,clear,film)) {
            val next = if (initial == film) original else film
            lock.lock(initial)
            lock.lock(next)
            assertSame(initial,lock.current(next))
            assertEquals(if (initial == film) "胶片 · 42%" else "原色",lock.current(next).label)
            lock.clear()
            assertSame(next,lock.current(next))
        }
    }

    @Test fun videoBadgesStayLegibleOnBrightScenes() {
        for ((text,background) in listOf(Color.White to videoRecordingBadge,Color.White to card,
            secondaryText to ink,gold to ink)) {
            assertEquals(1f,background.alpha,0f)
            assertTrue((text.luminance()+.05f)/(background.luminance()+.05f) >= 4.5f)
        }
    }

    private fun show(content: @Composable () -> Unit, check: (Float) -> Unit) {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            ui.runOnUiThread {
                activity.setContent {
                    val density = Density(LocalDensity.current.density,1.6f)
                    CompositionLocalProvider(LocalDensity provides density,LocalMotionEnabled provides false) {
                        MaterialTheme(colorScheme = cameraColors) { content() }
                    }
                }
            }
            ui.waitForIdle()
            try {
                check(activity.resources.displayMetrics.density)
            } finally {
                activity.setContentView(android.view.View(activity))
                ui.waitForIdle()
            }
        }
    }

    @Test fun landscapeDialSharesFinderWidthAndLeavesStopReachable() {
        val zoom = CameraZoom()
        zoom.attach(ZoomRange(.6f,8f),1f,24f) { _,done -> done(true) }
        var stopped = false
        show(content = {
            CameraLayout(true,tools = {},finder = {},hints = {},tray = {
                AnimatedTray(VideoTray.NONE) { ZoomBar(zoom) }
            },dock = {
                CaptureButton(true,"停止录像",video = true,recording = true) { stopped = true }
            })
        }) { density ->
            for (label in listOf("0.6","1","2")) {
                val bounds = ui.onNodeWithContentDescription("切换到 $label 倍")
                    .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                assertTrue(bounds.width >= 48*density-1 && bounds.height >= 48*density-1)
            }
            ui.onNodeWithContentDescription("切换到 2 倍").performTouchInput { longClick() }
            val dial = ui.onNodeWithContentDescription("变焦倍率").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(dial.width >= 240*density-1)
            val reading = ui.onNodeWithText("1× · 约 24 mm").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val collapse = ui.onNodeWithText("收起").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(reading.right <= collapse.left)
            ui.onNodeWithContentDescription("停止录像").assertIsDisplayed().performClick()
            ui.runOnIdle { assertTrue(stopped) }
        }
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port")
    fun portraitLongTrayPreservesFinderAndScrollableActions() {
        var done = false
        show(content = {
            CameraLayout(false,tools = {},finder = {},hints = {
                Box(Modifier.fillMaxSize().testTag("visible-room"))
            },tray = {
                AnimatedTray(ToolTray.CAMERA) {
                    repeat(12) { Text("相机参数 $it",Modifier.heightIn(min = 48.dp)) }
                    TextButton({ done = true }) { Text("完成") }
                }
            },modes = { ModeKey("视频",false,true) {} },dock = {
                CaptureButton(true,"拍照") {}
            })
        }) { density ->
            val room = ui.onNodeWithTag("visible-room").fetchSemanticsNode().boundsInRoot
            assertTrue("取景高度 ${room.height / density} dp",room.height >= 160*density-1)
            ui.onNodeWithText("视频").assertIsDisplayed()
            ui.onNodeWithContentDescription("拍照").assertIsDisplayed()
            ui.onNodeWithText("完成").performScrollTo().assertIsDisplayed().performClick()
            ui.runOnIdle { assertTrue(done) }
        }
    }
}
