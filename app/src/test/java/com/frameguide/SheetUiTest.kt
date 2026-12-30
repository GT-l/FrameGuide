package com.frameguide

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w568dp-h320dp-land")
class SheetUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    private fun show(content: @Composable () -> Unit, verify: () -> Unit) {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            ui.runOnUiThread {
                activity.setContent {
                    MaterialTheme(colorScheme = cameraColors, typography = cameraType) {
                        CompositionLocalProvider(LocalMotionEnabled provides false) { content() }
                    }
                }
            }
            ui.waitForIdle()
            try {
                verify()
            } finally {
                activity.setContentView(android.view.View(activity))
                ui.waitForIdle()
            }
        }
    }

    private fun assertFullyVisible(tag: String, measuredHeight: Int) {
        val node = ui.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode()
        assertTrue("measured height is zero", measuredHeight > 0)
        assertTrue("last control is clipped: ${node.boundsInRoot.height} < $measuredHeight",
            node.boundsInRoot.height >= measuredHeight - 1f)
    }

    @Test fun footerStaysVisibleAndLastFieldScrollsAboveIt() {
        var confirmed = false
        var height = 0
        show(content = {
            Panel("新建摄影配方", {}, footer = {
                Button({ confirmed = true }, Modifier.fillMaxWidth().testTag("commit")) { Text("保存") }
            }) {
                repeat(18) { Text("选项 $it", Modifier.height(48.dp)) }
                Text("末项", Modifier.height(48.dp).onSizeChanged { height = it.height }.testTag("end"))
            }
        }) {
            val button = ui.onNodeWithTag("commit").assertIsDisplayed()
            val initial = button.fetchSemanticsNode().boundsInRoot
            ui.onNodeWithTag("end").performScrollTo()
            assertFullyVisible("end", height)
            assertTrue(initial == button.fetchSemanticsNode().boundsInRoot)
            assertTrue(ui.onNodeWithTag("end").fetchSemanticsNode().boundsInRoot.bottom <= initial.top)
            button.performClick()
            ui.runOnIdle { assertTrue(confirmed) }
        }
    }

    @Test @Config(qualifiers = "w480dp-h160dp-land")
    fun tinyWindowScrollsActionIntoViewAndAllowsAccessibleDismiss() {
        var dismissed = 0
        var height = 0
        show(content = {
            Panel("编辑色彩", { dismissed++ }, footer = {
                Button({}, Modifier.fillMaxWidth().height(48.dp)
                    .onSizeChanged { height = it.height }.testTag("tiny-action")) { Text("保存") }
            }) {
                repeat(10) { Text("参数 $it", Modifier.height(48.dp)) }
            }
        }) {
            ui.onNodeWithTag("tiny-action").performScrollTo()
            assertFullyVisible("tiny-action", height)
            ui.onNodeWithContentDescription("关闭").assertIsDisplayed()
            val dismiss = androidx.compose.ui.semantics.SemanticsActions.Dismiss
            ui.onNode(SemanticsMatcher.keyIsDefined(dismiss)).performSemanticsAction(dismiss) { it() }
            ui.runOnIdle { assertTrue(dismissed == 1) }
        }
    }

    @Test fun busySheetLocksDismissUntilReady() {
        val busy = androidx.compose.runtime.mutableStateOf(true)
        var dismissed = 0
        show(content = {
            Panel("保存", { dismissed++ }, canDismiss = !busy.value) { Text("内容") }
        }) {
            ui.onNodeWithContentDescription("关闭").assertIsNotEnabled()
            ui.runOnIdle { busy.value = false }
            ui.onNodeWithContentDescription("关闭").assertIsEnabled().performClick()
            ui.runOnIdle { assertTrue(dismissed == 1) }
        }
    }

    @Test fun longPanelShowsWholeLastButtonWithLargeText() {
        RuntimeEnvironment.setFontScale(1.6f)
        try {
            var footerHeight = 0
            var clicked = false
            show(content = {
                Panel("镜头与标定", {}) {
                    repeat(12) { index -> Text("参数 ${index + 1}", Modifier.heightIn(min = 52.dp)) }
                    Button({ clicked = true }, Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .onSizeChanged { footerHeight = it.height }.testTag("last-action")) { Text("保存参数") }
                }
            }) {
                ui.onNodeWithContentDescription("关闭").assertIsDisplayed()
                ui.onNodeWithTag("last-action").performScrollTo()
                assertFullyVisible("last-action", ui.runOnIdle { footerHeight })
                ui.onNodeWithTag("last-action").performClick()
                ui.runOnIdle { assertTrue(clicked) }
            }
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test fun lazySheetCanRevealWholeLastItem() {
        var footerHeight = 0
        var clicked = false
        show(content = {
            Sheet("摄影配方", {}) { modifier ->
                LazyColumn(modifier.testTag("items")) {
                    items(18) { Text("配方 ${it + 1}", Modifier.heightIn(min = 60.dp)) }
                    item {
                        Button({ clicked = true }, Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            .onSizeChanged { footerHeight = it.height }.testTag("last-item")) { Text("应用配方") }
                    }
                }
            }
        }) {
            ui.onNodeWithTag("items").performScrollToIndex(18)
            assertFullyVisible("last-item", ui.runOnIdle { footerHeight })
            ui.onNodeWithTag("last-item").performClick()
            ui.runOnIdle { assertTrue(clicked) }
        }
    }

    @Test @Config(qualifiers = "w320dp-h320dp-port")
    fun bottomTrayCannotHideModeRowInSmallViewport() {
        var modeHeight = 0
        show(content = {
            CameraLayout(false, tools = {}, finder = {}, hints = {},
                tray = { Spacer(Modifier.fillMaxWidth().height(248.dp)) },
                modes = {
                    Box(Modifier.height(48.dp).width(60.dp).onSizeChanged { modeHeight = it.height }
                        .testTag("mode-control"))
                }, dock = {})
        }) {
            assertFullyVisible("mode-control", ui.runOnIdle { modeHeight })
        }
    }
}
