package com.frameguide

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** P0-1 横屏提示区裁切与 P0-2 TalkBack「原色对比」开关回归。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class P0UiRegressionTest {
    @get:Rule val ui = createEmptyComposeRule()

    private fun isolated(block: (ComponentActivity) -> Unit) {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            block(activity)
            ui.waitForIdle()
            activity.setContentView(android.view.View(activity))
            ui.waitForIdle()
        }
    }

    @Test @Config(qualifiers = "w873dp-h393dp-land")
    fun landscapeTrayReservesHintsWithoutOverlap() {
        val s = Studio().apply { ready = true; seconds = 3; countdown = 3; framing = Framing.CENTER }
        isolated { activity ->
            ui.runOnUiThread {
                activity.setContent {
                    MaterialTheme {
                        CameraLayout(true, tools = {}, finder = {}, hints = {
                            Guidance(s, "调整位置")
                        },tray = { Box(Modifier.fillMaxWidth().height(248.dp)) },modes = {},dock = {})
                    }
                }
            }
            val guidance = ui.onNode(hasText("即将自动拍摄")).fetchSemanticsNode().boundsInRoot
            val countdown = ui.onNodeWithContentDescription("倒计时 3 秒").fetchSemanticsNode().boundsInRoot
            val cancel = ui.onNodeWithText("取消自动拍摄").fetchSemanticsNode().boundsInRoot
            assertTrue("引导提示与倒计时重叠",countdown.top >= guidance.bottom)
            assertTrue("倒计时与取消按钮重叠",cancel.top >= countdown.bottom)
            val root = ui.onRoot().fetchSemanticsNode().boundsInRoot
            assertTrue("取消按钮超出版面",cancel.bottom <= root.bottom)
        }
    }

    @Test @Config(qualifiers = "w390dp-h844dp")
    fun compareIsTalkBackSwitchWithPersistentToggle() {
        isolated { activity ->
            lateinit var state: ColorState
            ui.runOnUiThread {
                activity.setContent {
                    MaterialTheme {
                        val scope = androidx.compose.runtime.rememberCoroutineScope()
                        val create: () -> ColorState = { ColorState(activity,scope) {} }
                        val color = androidx.compose.runtime.remember(scope, calculation = create)
                        androidx.compose.runtime.SideEffect { state = color }
                        androidx.compose.runtime.LaunchedEffect(Unit) {
                            color.select(LutEntry.make("mono","黑白","内置",CubeLut.preset("mono")))
                        }
                        ColorBar(color,PhotoOutput.ORIGINAL,Studio()) {}
                    }
                }
            }
            ui.onNodeWithContentDescription("滤镜调节").performClick()
            ui.waitUntil(5000) { ui.onAllNodesWithText("按住对比").fetchSemanticsNodes().isNotEmpty() }
            val node = ui.onNodeWithContentDescription("原色对比")
            node.assertIsDisplayed().assertIsOff()
            assertEquals(Role.Switch,node.fetchSemanticsNode().config[SemanticsProperties.Role])
            assertTrue(node.fetchSemanticsNode().config[SemanticsProperties.StateDescription].isNotEmpty())
            // TalkBack 双击只触发 onClick，没有 release：必须可开可关，不能卡在开启态。
            node.performSemanticsAction(SemanticsActions.OnClick) { it() }
            ui.waitForIdle()
            assertTrue(ui.runOnIdle { state.comparing })
            node.assertIsOn()
            assertEquals("原色预览",node.fetchSemanticsNode().config[SemanticsProperties.Text].first().text)
            node.performSemanticsAction(SemanticsActions.OnClick) { it() }
            ui.waitForIdle()
            assertFalse(ui.runOnIdle { state.comparing })
            node.assertIsOff()
        }
    }
}
