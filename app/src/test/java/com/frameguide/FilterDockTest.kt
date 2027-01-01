package com.frameguide

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

class FilterDockTest : FinderFixture() {
    @Test @Config(qualifiers="w390dp-h844dp-port-xhdpi")
    fun photo() = checkDock("photo")

    @Test @Config(qualifiers="w640dp-h320dp-land-xhdpi")
    fun landscape() = checkDock("landscape")

    @Test @Config(qualifiers="w320dp-h568dp-port-xhdpi")
    fun small() = checkDock("small")

    @Test fun videoColorEntryKeepsRecordControlAndSelection() = isolated { activity ->
        val zoom = CameraZoom()
        val view = androidx.camera.view.PreviewView(activity)
        activity.setContent {
            val scope = rememberCoroutineScope()
            val create: () -> ColorState = { ColorState(activity,scope) {} }
            val colors = remember(scope, calculation = create)
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density,1.8f)) {
                VideoFinder(activity,view,null,0,false,colors.preview,colors.name,zoom,ClipSpec(),false,
                    onSpec = {}, onFlip = {}, onAudio = {}, colors = colors,
                    colorBar = { done -> VideoColorBar(colors,zoom,done) }) {}
            }
        }
        val shutter = button("开始录像")
        val before = shutter.fetchSemanticsNode().boundsInRoot
        button("色彩").performClick()
        waitForEnabled("清透")
        button("清透").performClick()
        waitForUi(5000) { ui.onAllNodes(label("清透") and isSelected()).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(before,shutter.fetchSemanticsNode().boundsInRoot)
        button("滤镜调节").performClick()
        ui.onNodeWithContentDescription("调色强度").assertIsDisplayed()
        button("收起滤镜").assertIsDisplayed().performClick()
        button("色彩").performClick()
        button("清透").assertIsSelected()
        shutter.assertIsNotEnabled()
    }

    private fun checkDock(name: String) {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(android.Manifest.permission.CAMERA)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val finder = ui.onNodeWithTag("photo-finder")
            fun picture(step: String) {
                ui.waitForIdle()
                scenario.onActivity {
                    val view = it.window.decorView
                    val bmp = Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
                    view.draw(android.graphics.Canvas(bmp))
                    val folder = File("build/reports/dock").apply { mkdirs() }
                    File(folder,"$name-$step.png").outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG,100,out) }
                    bmp.recycle()
                }
            }
            waitForEnabled("滤镜")
            val before = finder.fetchSemanticsNode().boundsInRoot
            picture("closed")
            button("滤镜").performScrollTo().performClick()
            waitForEnabled("清透")
            picture("open")
            assertEquals(before,finder.fetchSemanticsNode().boundsInRoot)
            button("清透").performClick()
            waitForUi(5000) { ui.onAllNodes(label("清透") and isSelected()).fetchSemanticsNodes().isNotEmpty() }
            picture("selected")
            assertEquals(before,finder.fetchSemanticsNode().boundsInRoot)
            val bar = ui.onNodeWithTag("filter-dock")
            assertTrue(bar.fetchSemanticsNode().boundsInRoot.top >= before.bottom - 1f)
            button("拍照").assertIsDisplayed().assertIsNotEnabled()
            finder.performTouchInput { click(androidx.compose.ui.geometry.Offset(width*.22f,height*.3f)) }
            bar.assertDoesNotExist()
            button("滤镜").performClick()
            button("清透").assertIsSelected()
            button("滤镜调节").performClick()
            ui.onNodeWithContentDescription("调色强度").assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(.37f) }
            ui.onNodeWithText("37%").assertIsDisplayed()
            assertEquals(before,finder.fetchSemanticsNode().boundsInRoot)
            button("返回滤镜列表").performClick()
            button("原色").performClick().assertIsSelected()
            button("收起滤镜").performClick()
            assertEquals(before,finder.fetchSemanticsNode().boundsInRoot)
            if (name == "photo") {
                for ((mode,ratio) in listOf("景物" to "16:9","专业" to "铺满")) {
                    moreAction("画幅与保存")
                    button(ratio).performScrollTo().performClick()
                    button("关闭").performClick()
                    button(mode).performClick()
                    val frame = finder.fetchSemanticsNode().boundsInRoot
                    button("滤镜").performClick()
                    picture(mode)
                    assertEquals(frame,finder.fetchSemanticsNode().boundsInRoot)
                    assertTrue(bar.fetchSemanticsNode().boundsInRoot.top >= frame.bottom - 1f)
                    button("收起滤镜").performClick()
                    button(mode).assertIsSelected()
                }
            }
        }
    }
}
