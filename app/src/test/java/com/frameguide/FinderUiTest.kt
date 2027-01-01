package com.frameguide

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
// 配方与模板库在 Dispatchers.IO 多线程上访问。旧版 SQLite 影子要求连接与线程绑定，
// 换线程即抛「非法连接指针」；原生 SQLite 没有这个限制。
@org.robolectric.annotation.SQLiteMode(org.robolectric.annotation.SQLiteMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp")
abstract class FinderFixture {
    @get:Rule val ui = createEmptyComposeRule()

    // Each Robolectric application owns its SQLite connections. Never reuse a prior sandbox's Room DAO.
    @org.junit.After fun releaseTestDatabase() {
        synchronized(StudioDatabase::class.java) {
            val field = StudioDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }
            (field.get(null) as? StudioDatabase)?.close()
            field.set(null, null)
        }
    }

    protected fun launch(block: () -> Unit) {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.CAMERA)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                ui.waitForIdle()
                // Let the new Activity commit its first layout before injecting the first touch.
                ui.mainClock.advanceTimeByFrame()
                ui.waitForIdle()
                block()
                ui.waitForIdle()
            } finally {
                scenario.onActivity { it.setContentView(android.view.View(it)) }
                shadowOf(android.os.Looper.getMainLooper()).idle()
            }
        }
    }
    // 单独测试控件时只创建一个组合，避免先启动相机页再替换它的内容。
    protected fun isolated(block: (ComponentActivity) -> Unit) {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            try {
                block(activity)
                ui.waitForIdle()
            } finally {
                // 断言失败时也要摘掉根视图，避免遗留动画阻塞下一例。
                activity.setContentView(android.view.View(activity))
                shadowOf(android.os.Looper.getMainLooper()).idle()
            }
        }
    }

    protected fun label(text: String) = hasText(text) or hasContentDescription(text)
    protected fun button(text: String) = ui.onNode(label(text))
    protected fun moreAction(name: String) {
        waitForEnabled("更多")
        button("更多").performClick()
        waitForEnabled(name)
        button(name).performScrollTo().assertIsDisplayed().performClick()
    }
    // Compose's virtual frame clock alone does not run all callbacks posted by IO to
    // Robolectric's paused Android main Looper. Drain due work without advancing timeouts.
    protected fun waitForUi(timeout: Long, condition: () -> Boolean) {
        ui.waitUntil(timeout) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            condition()
        }
    }

    protected fun waitForEnabled(text: String) {
        try {
            waitForUi(10000) {
                ui.onAllNodes(label(text) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("等待控件超时 $text\n" + ui.onAllNodes(isRoot()).printToString(maxDepth = 7), timeout)
        }
    }

    protected fun applyNamedRecipe(title: String) {
        val target = hasContentDescription("套用配方「$title」") and isEnabled()
        waitForUi(10000) { ui.onAllNodes(target).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(target).performClick()
    }

}

class FinderModesTest : FinderFixture() {
    @Test fun pendingLayoutCannotBindAfterCancellationOrPause() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val view = android.view.View(activity)
            val main = shadowOf(android.os.Looper.getMainLooper())
            var calls = 0
            repeat(50) {
                val request = PreviewBinding(view,activity)
                request.schedule { calls++ }
                if (it % 2 == 0) main.idle()
                request.cancel()
                request.schedule { calls++ }
            }
            view.layout(0,0,360,480)
            main.idle()
            org.junit.Assert.assertEquals(0,calls)
            val waiting = PreviewBinding(view,activity)
            controller.pause()
            waiting.schedule { calls++ }
            main.idle()
            controller.resume()
            org.junit.Assert.assertEquals(0,calls)
            val current = PreviewBinding(view,activity)
            current.schedule { calls++ }
            current.schedule { calls++ }
            main.idle()
            view.layout(0,0,480,360)
            org.junit.Assert.assertEquals(1,calls)
        }
    }

    @Test fun returningWithoutCameraPermissionPreservesModesAndShutterPosition() {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.CAMERA)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                ui.waitForIdle()
                val shutter = button("拍照").fetchSemanticsNode().boundsInRoot
                for (mode in listOf("景物","专业","照片")) {
                    button(mode).performScrollTo().performClick()
                    ui.waitForIdle()
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                    ui.waitForIdle()
                    button(mode).assertIsSelected()
                    button("视频").assertIsNotEnabled()
                    button("开启相机").assertExists()
                    org.junit.Assert.assertEquals(shutter,button("拍照").assertIsNotEnabled().fetchSemanticsNode().boundsInRoot)
                }
            } finally {
                scenario.onActivity { it.setContentView(android.view.View(it)) }
                shadowOf(android.os.Looper.getMainLooper()).idle()
            }
        }
    }

    @Test fun recoveryFromFinderPublishesCommittedUriToRecentAndIgnoresCancelledDiscard() {
        val app = RuntimeEnvironment.getApplication()
        val store = Robolectric.buildContentProvider(PublishedMediaTest.Store::class.java).create("media").get()
        val source = java.io.File.createTempFile("shot-",".jpg",app.cacheDir).apply { writeText("private") }
        check(PendingPhotos.keep(app.noBackupFilesDir,source,Shot(FrameGeometry(),PhotoOutput.ORIGINAL)))
        launch {
            waitForEnabled("丢弃照片")
            button("丢弃照片").performScrollTo().performClick()
            button("返回").performClick()
            org.junit.Assert.assertTrue(store.done.isEmpty())
            button("按拍摄时的设置重试").performScrollTo().performClick()
            waitForEnabled("查看刚拍的照片")
            org.junit.Assert.assertEquals(1,store.done.size)
            org.junit.Assert.assertTrue(PendingPhotos.list(app.noBackupFilesDir).isEmpty())
            org.junit.Assert.assertEquals(store.done.single().toString(),
                app.getSharedPreferences("recentCapture",0).getString("uri",null))
            button("查看刚拍的照片").performClick()
            var viewed: android.content.Intent? = null
            waitForUi(5000) {
                viewed = shadowOf(app).nextStartedActivity
                viewed != null
            }
            org.junit.Assert.assertEquals(android.content.Intent.ACTION_VIEW,viewed?.action)
            org.junit.Assert.assertEquals(store.done.single(),viewed?.data)
            org.junit.Assert.assertEquals("image/jpeg",viewed?.type)
            org.junit.Assert.assertTrue(viewed!!.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        }
    }


    @Test fun dockGridAndFilterReturnToSameMode() = launch {
        button("构图参考线").performClick()
        button("黄金分割").performScrollTo().performClick().assertIsSelected()
        button("完成").performScrollTo().performClick()
        button("滤镜").performClick()
        button("滤镜调节").performClick()
        waitForEnabled("亮度")
        button("亮度").performScrollTo().performClick()
        button("复位").performScrollTo().assertIsDisplayed()
        button("收起滤镜").performScrollTo().performClick()
        button("照片").assertIsSelected()
    }

    @Test fun sceneryProfessionalAndPhotoRemainReachable() = launch {
        button("景物").performScrollTo().performClick().assertIsSelected()
        button("美食辅助").performClick().assertIsSelected()
        button("自拍").assertIsNotEnabled()
        button("专业").performScrollTo().performClick().assertIsSelected()
        waitForEnabled("专业参数 景深")
        button("专业参数 景深").performScrollTo().performClick()
        button("景深刻度").assertIsDisplayed()
        button("专业参数 EV").assertIsNotEnabled()
        button("专业参数 景深").performClick()
        button("景深刻度").assertDoesNotExist()
        button("照片").performScrollTo().performClick().assertIsSelected()
        button("自拍").assertIsEnabled()
        button("暂无拍摄记录").assertIsNotEnabled()
    }

    @Test fun noPermissionStillAllowsTemplates() = launch {
        button("拍照").assertIsNotEnabled()
        button("开启相机").assertIsDisplayed()
        button("参考拍摄").performClick()
        waitForEnabled("套用模板「自然站姿」")
        button("自然站姿").performClick()
        waitForEnabled("镜像")
        button("镜像").performClick()
        button("隐藏参考").performClick()
        button("镜像").assertDoesNotExist()
        button("自拍").assertIsNotEnabled()
        button("显示参考").performClick()
        button("镜像").assertIsSelected()
        button("撤销").assertIsEnabled().performClick()
        button("撤销").assertIsNotEnabled()
        button("保存模板").performScrollTo().assertIsDisplayed().performClick()
        button("保存到模板库").assertExists()
        button("关闭").performClick()
        button("导入参考照").assertIsEnabled()
        button("模板").performClick()
        button("导入单人参考照").assertExists()
    }

    @Test fun cameraModesAndCalibrationOpen() = launch {
        moreAction("锁定背景")
        button("锁定无人背景").assertIsNotEnabled()
        moreAction("镜头模拟")
        waitForEnabled("器材与标定 · 后置")
        button("器材与标定 · 后置").performClick()
        button("镜头与标定").assertExists()
        button("关闭").performClick()
        button("切前置").performClick()
        button("器材与标定 · 前置").assertExists()
    }

    @Test @Config(qualifiers = "w568dp-h320dp-land")
    fun compactLandscapeCanDismissSettings() = launch {
        button("更多").performScrollTo().assertIsDisplayed().performClick()
        button("关闭").assertIsDisplayed().performClick()
        button("拍照").assertIsDisplayed().assertIsNotEnabled()
    }

    @Test @Config(qualifiers = "w320dp-h568dp")
    fun largeTextStillAllowsShutterAndRatioSelection() {
        RuntimeEnvironment.setFontScale(1.6f)
        try {
            launch {
                button("拍照").assertIsDisplayed()
                button("画幅").performClick()
                button("16:9").performScrollTo().performClick().assertIsSelected()
                button("完成").assertIsDisplayed().performClick()
            }
        } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    @Test @Config(qualifiers = "w360dp-h792dp-port")
    fun portraitLastActionsClearBottomEdge() = launch {
        fun checkLast(label: String) {
            val item = button(label).performScrollTo().assertIsDisplayed()
            val node = item.fetchSemanticsNode()
            val bounds = node.boundsInRoot
            val root = generateSequence(node) { it.parent }.last().boundsInRoot
            org.junit.Assert.assertTrue("clipped: $label", bounds.height >= node.size.height - 1f)
            org.junit.Assert.assertTrue("unsafe bottom: $label", root.bottom - bounds.bottom >= 40f * ui.density.density)
            item.performClick()
        }
        button("更多").performClick()
        checkLast("关于与更新")
        button("检查更新").assertExists()
        button("关闭").performClick()
        button("画幅与保存").performScrollTo().performClick()
        button("铺满").performScrollTo().performClick()
        checkLast("恢复默认画幅")
        button("4:3").assertIsSelected()
    }

    @Test fun quickRatioAndFreeShootingAreReachable() = launch {
        button("画幅").performClick()
        button("1:1").performScrollTo().performClick().assertIsSelected()
        button("完成").performClick()
        button("更多").performClick()
        button("黄金分割").performScrollTo().performClick().assertIsSelected()
        button("自由拍").performScrollTo().performClick().assertIsSelected()
        button("关闭").performClick()
        button("自拍").assertIsNotEnabled()
        button("画幅").performClick()
        button("全部比例").performClick()
        button("1:1").assertIsSelected()
        button("半透明").performScrollTo().performClick().assertIsSelected()
        button("原图和成片").performScrollTo().performClick().assertIsSelected()
        button("恢复默认画幅").performScrollTo().performClick()
        button("4:3").assertIsSelected()
    }

    @Test fun rejectsBadCustomRatioAndAllowsFlipping() = launch {
        button("画幅").performClick()
        button("自定义").performScrollTo().performClick()
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("0")
        button("应用自定义比例").assertIsNotEnabled()
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("5")
        button("应用自定义比例").performScrollTo().performClick()
        button("横幅").assertIsSelected()
        button("竖幅").performScrollTo().performClick().assertIsSelected()
        button("关闭").performClick()
    }

}

class FinderZoomTest : FinderFixture() {
    @Test fun visibleReadyCueRetractsOnLoss() {
        val s = Studio().apply { ready = true; chooseGuide(GuideChoice.PORTRAIT); framing = Framing.CENTER }
        val pose = preset(false).joints
        isolated { activity ->
            ui.runOnUiThread {
                activity.setContent { Box { Guidance(s, "调整位置") } }
            }
            ui.runOnIdle { s.updateAt(pose,0) }
            button("保持不动").assertIsDisplayed()
            ui.runOnIdle { s.updateAt(pose,300); s.updateAt(pose,600) }
            button("可以拍了 · 点快门").assertIsDisplayed()
            ui.runOnIdle { s.updateAt(emptyList(),700) }
            button("可以拍了 · 点快门").assertDoesNotExist()
            button("调整位置").assertIsDisplayed()
        }
    }

    @Test fun selfieButtonDirectlyOpensCountdown() = launch {
        button("自拍").assertIsDisplayed().performClick()
        button("自动自拍").assertIsDisplayed()
        button("3 秒").assertIsNotEnabled()
        button("5 秒").assertIsNotEnabled()
    }

    @Test fun imageImportsUseSingleImagePhotoPickerAndRespectCancel() {
        val picker = PhotoPicker()
        val intent = picker.createIntent(RuntimeEnvironment.getApplication(),Unit)
        org.junit.Assert.assertEquals(android.provider.MediaStore.ACTION_PICK_IMAGES,intent.action)
        org.junit.Assert.assertEquals("image/*",intent.type)
        org.junit.Assert.assertFalse(intent.getBooleanExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE,false))
        val uri = android.net.Uri.parse("content://media/picker/42")
        val result = android.content.Intent().setData(uri)
        org.junit.Assert.assertNull(picker.parseResult(android.app.Activity.RESULT_CANCELED,result))
        org.junit.Assert.assertEquals(uri,picker.parseResult(android.app.Activity.RESULT_OK,result))
    }

    @Test fun intermediateZoomDoesNotResizePreviewOrMoveButtons() {
        val zoom = CameraZoom()
        zoom.attach(ZoomRange(.6f,8f),1f,24f) { _,done -> done(true) }
        isolated { activity ->
            ui.runOnUiThread {
                activity.setContent {
                    val density = Density(LocalDensity.current.density,1.25f)
                    CompositionLocalProvider(LocalDensity provides density) {
                        MaterialTheme {
                            FinderArea(Modifier.size(380.dp,440.dp),54.dp,{
                                Box(Modifier.fillMaxSize().testTag("preview"))
                            },{},{ ZoomBar(zoom) })
                        }
                    }
                }
            }
            fun preview() = ui.onNodeWithTag("preview").fetchSemanticsNode().boundsInRoot
            fun buttonBounds() = button("切换到 2 倍").fetchSemanticsNode().boundsInRoot
            val before = preview()
            val button = buttonBounds()
            for (value in listOf(1.4f,2f,3.8f,5f,.6f,1f)) {
                ui.runOnIdle { zoom.set(value) }
                org.junit.Assert.assertEquals("preview at $value",before,preview())
                org.junit.Assert.assertEquals("2x control at $value",button,buttonBounds())
            }
        }
    }

    @Test fun zoomControlsSwitchDragAndRespectTemplateEditing() {
        val studio = Studio().apply {
            load(preset(false),null)
            ready = true
            zoom.attach(ZoomRange(.6f,8f),1f,24f) { _,done -> done(true) }
        }
        isolated { activity ->
            ui.runOnUiThread {
                activity.setContent {
                    Column {
                        Box(Modifier.size(300.dp).testTag("finder").finderGesture(studio.zoom,studio))
                        ZoomBar(studio.zoom)
                    }
                }
            }
            button("切换到 2 倍").performClick()
            button("约 48 mm").assertIsDisplayed()
            ui.onNodeWithTag("fg_zoom_2_on").assertIsSelected().assertHasClickAction()
            button("切换到 2 倍").performTouchInput { longClick() }
            button("变焦倍率").performTouchInput { swipeLeft() }
            ui.runOnIdle { check(studio.zoom.ratio > 2f) }
            button("变焦倍率").performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
            button("收起").performClick()
            fun pinchOut() = ui.onNodeWithTag("finder").performTouchInput {
                pinch(centerLeft + (center-centerLeft)*.7f,centerRight - (centerRight-center)*.7f,
                    centerLeft,centerRight)
            }
            val original = studio.template
            pinchOut()
            val cameraRatio = ui.runOnIdle {
                check(studio.zoom.ratio > 1f && studio.template == original)
                studio.menu = Menu.EDIT
                studio.zoom.ratio
            }
            pinchOut()
            ui.runOnIdle {
                check(studio.zoom.ratio == cameraRatio && studio.template!!.place.zoom > 1f)
            }
        }
    }

}

class FinderColorVideoTest : FinderFixture() {
    @Test fun originalOnlyRequiresExplicitOptInForGradedCopy() = launch {
        moreAction("画幅与保存")
        button("仅原图").performScrollTo().performClick()
        button("关闭").performClick()
        button("滤镜").performClick()
        waitForEnabled("清透")
        button("清透").performClick()
        button("滤镜调节").performClick()
        waitForEnabled("同时保存成片")
        button("滤镜仅预览").assertExists()
        button("同时保存成片").performScrollTo().performClick()
        button("滤镜仅预览").assertDoesNotExist()
        button("收起滤镜").performScrollTo().performClick()
        moreAction("画幅与保存")
        button("原图和成片").performScrollTo().assertIsSelected()
    }


    @Test fun offlineVideoScreenOffersSpecColorAndExitButNeverStarts() {
        val grade = Grade(CubeLut.preset("film"),.75f)
        var exited = false
        var flipped = false
        val spec = androidx.compose.runtime.mutableStateOf(ClipSpec())
        isolated { activity ->
            ui.runOnUiThread {
                val view = androidx.camera.view.PreviewView(activity)
                activity.setContent {
                    VideoFinder(activity,view,null,0,false,grade,"胶片",CameraZoom(),spec.value,true,
                        onSpec = { spec.value = it }, onFlip = { flipped = true }, onAudio = {},
                        colorBar = { androidx.compose.material3.Text("色彩条") }) { exited = true }
                }
            }
            button("开始录像").assertIsNotEnabled()
            ui.onNodeWithText("胶片 · 75% · 1080p · 30fps · 静音").assertExists()
            button("开启录音").performClick()
            ui.runOnIdle { org.junit.Assert.assertTrue(spec.value.audio) }
            button("录像设置").performClick()
            ui.waitForIdle()
            button("4K").performClick()
            ui.runOnIdle { org.junit.Assert.assertEquals(ClipQuality.UHD,spec.value.quality) }
            button("60fps").performClick()
            ui.runOnIdle { org.junit.Assert.assertEquals(60,spec.value.fps) }
            button("120fps").performClick()
            button("防抖").performClick()
            button("镜头与诊断").performScrollTo().performClick()
            ui.waitForIdle()
            ui.onNodeWithText("请求 · 4K · 120fps · 防抖 · 有声").assertExists()
            ui.onNodeWithText("尚未选定录像规格").assertExists()
            button("关闭防抖").performScrollTo().performClick()
            button("关闭滤镜").performScrollTo().performClick()
            button("恢复滤镜").assertExists()
            ui.onNodeWithText("请求 · 4K · 120fps · 有声").assertExists()
            button("关闭").performClick()
            ui.waitForIdle()
            button("切前置").performClick()
            ui.runOnIdle { org.junit.Assert.assertTrue(flipped) }
            button("色彩").performClick()
            ui.waitForIdle()
            button("色彩条").assertExists()
            button("返回拍照").performClick()
            ui.runOnIdle { org.junit.Assert.assertTrue(exited) }
        }
    }

    @Test fun recordingRequiresCameraAndIsMarkedSilent() = launch {
        button("视频").assertIsDisplayed().assertIsNotEnabled()
        button("开启相机").assertIsDisplayed()
        button("拍照").assertIsNotEnabled()
    }

    @Test fun matchExplainsLocalStorageBeforeOpeningPicker() = launch {
        moreAction("色彩")
        button("滤镜调节").performClick()
        button("参考配色").performScrollTo().performClick()
        button("参考照片配色").assertExists()
        button("选择配色照片").assertIsEnabled()
        button("使用当前参考照片").assertDoesNotExist()
        button("关闭").performClick()
        button("收起滤镜").performClick()
        button("拍照").assertIsNotEnabled()
    }

    @Test fun colorToolbarAppliesAndClearsWithoutCameraPermission() = launch {
        moreAction("色彩")
        waitForUi(5000) { ui.onAllNodesWithText("清透").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(1 + LutEntry.defaults.keys.indexOf("mono"))
        button("黑白").performScrollTo().performClick()
        button("滤镜调节").performClick()
        waitForUi(5000) { ui.onAllNodesWithText("按住对比").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("调色强度").assertExists()
        button("管理").performScrollTo().performClick()
        button("色彩库").assertExists()
        button("关闭").performClick()
        button("返回滤镜列表").performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        button("原色").performScrollTo().performClick()
        button("按住对比").assertDoesNotExist()
        button("收起滤镜").performClick()
        button("拍照").assertIsNotEnabled()
    }

    @Test fun strengthAndCompareDrivePreviewWithoutCameraFrames() {
        isolated { activity ->
            lateinit var state: ColorState
            var photo: Grade? = null
            var preview: Grade? = null
            ui.runOnUiThread {
                activity.setContent {
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    val create: () -> ColorState = { ColorState(activity,scope) { error(it) } }
                    val color = androidx.compose.runtime.remember(scope, calculation = create)
                    androidx.compose.runtime.SideEffect { state = color }
                    BindGrade(color) { actual, live -> photo = actual; preview = live }
                }
            }
            ui.runOnIdle { state.select(LutEntry.make("mono","黑白","内置",CubeLut.preset("mono"))) }
            waitForUi(5000) { preview != null }
            ui.runOnIdle { state.strength = .42f }
            ui.runOnIdle {
                org.junit.Assert.assertEquals(.42f,preview!!.strength)
                state.comparing = true
            }
            ui.runOnIdle {
                org.junit.Assert.assertEquals(0f,preview!!.strength)
                org.junit.Assert.assertEquals(.42f,photo!!.strength)
                state.comparing = false
            }
            ui.runOnIdle {
                org.junit.Assert.assertEquals(.42f,preview!!.strength)
                state.tone = Develop(brightness = .3f)
            }
            waitForUi(5000) { preview?.tone?.brightness == .3f }
            ui.runOnIdle {
                org.junit.Assert.assertSame(photo!!.lut,preview!!.lut)
                org.junit.Assert.assertEquals(.42f,preview!!.strength)
                org.junit.Assert.assertEquals(photo,preview)
                state.reset()
            }
            ui.runOnIdle { org.junit.Assert.assertNull(photo); org.junit.Assert.assertNull(preview) }
        }
    }

}

class FinderRecipeTest : FinderFixture() {
    @Test fun sampleThenSaveAndReuseRecipe() = launch {
        moreAction("摄影配方")
        waitForEnabled("保存当前设置为配方")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("清透人像"))
        waitForEnabled("清透人像")
        button("清透人像").performClick()
        waitForEnabled("镜像")
        button("更多").performClick()
        button("色彩").assertIsEnabled()
        button("关闭").performClick()
        moreAction("摄影配方")
        waitForEnabled("保存当前设置为配方")
        button("保存当前设置为配方").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("旅行人像")
        waitForEnabled("保存配方")
        button("保存配方").assertIsEnabled().performClick()
        waitForEnabled("套用配方「旅行人像」")
        button("套用").assertIsEnabled()
        button("旅行人像").assertIsDisplayed()
        ui.onNode(hasText("1×",substring = true) and !hasClickAction()).assertIsDisplayed()
        button("关闭").performClick()
        button("照片").performClick()
        waitForEnabled("更多")
        moreAction("摄影配方")
        applyNamedRecipe("旅行人像")
        waitForEnabled("镜像")
        button("拍照").assertIsNotEnabled()
    }

    @Test fun reopeningStoredRecipesAlwaysShowsTheLoadedList() {
        val store = StudioDatabase.database(RuntimeEnvironment.getApplication())
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            storeRecipe(store,"反复打开",sampleRecipes.last().second,null)
        }
        launch {
            repeat(4) {
                waitForEnabled("更多")
                moreAction("摄影配方")
                waitForEnabled("套用配方「反复打开」")
                button("反复打开").assertIsDisplayed()
                button("关闭").performClick()
                button("反复打开").assertDoesNotExist()
            }
        }
    }

    @Test fun deletingReferencedTemplateOffersRepairBeforeApply() {
        val store = StudioDatabase.database(RuntimeEnvironment.getApplication())
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val draft = sampleRecipes.first().second.copy(templateId=null,lutId="absent")
            val row = storeRecipe(store,"待修复",draft,preset(false))
            store.library().remove(row.templateId!!)
        }
        launch {
            moreAction("摄影配方")
            applyNamedRecipe("待修复")
            waitForEnabled("改用构图")
            button("保存替换并套用").assertIsNotEnabled()
            button("改用构图").performClick()
            button("原色").performClick()
            button("保存替换并套用").performClick()
            waitForEnabled("更多")
            button("更多").performClick()
            button("色彩").assertExists()
            button("三分").assertIsSelected()
        }
    }

}

class FinderToolsTest : FinderFixture() {
    @Test fun reviewOnlyAppearsAfterPublishAndIsDisabledDuringCapture() {
        var opens = 0
        val visible = androidx.compose.runtime.mutableStateOf(false)
        val enabled = androidx.compose.runtime.mutableStateOf(false)
        isolated { activity ->
            ui.runOnUiThread {
                activity.setContent {
                    ReviewButton("回看", enabled.value, if (visible.value) ({ opens++ }) else null)
                }
            }
            button("回看").assertDoesNotExist()
            ui.runOnIdle { visible.value = true }
            button("回看").assertIsNotEnabled()
            ui.runOnIdle { enabled.value = true }
            button("回看").assertIsEnabled().assertIsDisplayed().performClick()
            ui.runOnIdle { org.junit.Assert.assertEquals(1,opens) }
        }
    }

    @Test fun switchGuidanceAndLiveWithoutEnteringProfessionalControls() = launch {
        button("专业相机").assertDoesNotExist()
        button("查看刚拍的照片").assertDoesNotExist()
        button("实况").performClick().assertIsSelected()
        moreAction("景物指导")
        button("关闭").performClick()
        button("自拍").assertIsNotEnabled()
        moreAction("人像")
        button("关闭").performClick()
        button("自拍").assertIsEnabled()
        button("实况").performClick().assertIsNotSelected()
        button("参考拍摄").performClick()
        waitForEnabled("套用模板「自然站姿」")
        button("自然站姿").performClick()
        waitForEnabled("照片")
        button("照片").performClick().assertIsSelected()
        button("镜像").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w568dp-h320dp-land")
    fun landscapeCanReachLastSettingAndReturnToShutter() = launch {
        moreAction("关于与更新")
        val last = button("安装本地 APK").performScrollTo().assertIsDisplayed().fetchSemanticsNode()
        val footer = button("检查更新").assertIsDisplayed().fetchSemanticsNode()
        org.junit.Assert.assertTrue(last.boundsInRoot.height >= last.size.height - 1f)
        org.junit.Assert.assertTrue(footer.boundsInRoot.height >= footer.size.height - 1f)
        org.junit.Assert.assertTrue(last.boundsInRoot.bottom <= footer.boundsInRoot.top)
        button("关闭").performClick()
        button("关闭").performClick()
        button("拍照").assertIsDisplayed()
    }

    @Test fun motionFormatSelectionIsIndependentFromCompanionVideo() = launch {
        moreAction("专业相机")
        button("实况照片").performScrollTo().performClick()
        button("自动").performScrollTo().assertIsSelected()
        button("OPlus 兼容").performScrollTo().performClick().assertIsSelected()
        button("Google 标准").performScrollTo().performClick().assertIsSelected()
        button("另存兼容短片").performScrollTo().assertIsOff()
        button("收起专业相机").assertIsDisplayed().performClick()
        button("实况").assertIsSelected()
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("optics",0)
        ui.runOnIdle {
            org.junit.Assert.assertEquals("STANDARD",prefs.getString(MotionFormat.KEY,null))
        }
    }

    @Test fun sensorChoicesPopulateEditableFields() = launch {
        moreAction("镜头模拟")
        waitForEnabled("器材与标定 · 后置")
        button("器材与标定 · 后置").performClick()
        button("XPan").performScrollTo().performClick().assertIsSelected()
        ui.onAllNodes(hasSetTextAction())[1].assertTextContains("65.0")
        ui.onAllNodes(hasSetTextAction())[2].assertTextContains("24.0")
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("62")
        button("XPan").assertIsNotSelected()
        button("关闭").performClick()
    }

    @Test fun toolsSwitchInPlaceAndDismiss() = launch {
        moreAction("色彩")
        button("滤镜调节").performClick()
        button("导入 LUT").performScrollTo().assertIsDisplayed()
        button("画幅").performClick()
        button("导入 LUT").assertDoesNotExist()
        button("全部比例").assertIsDisplayed()
        button("完成").performClick()
        button("更多").performClick()
        button("三分").assertIsSelected()
    }

    @Test fun poseAdjustmentAllowsRepeatedMovesWithoutReopening() = launch {
        button("参考拍摄").performClick()
        waitForEnabled("套用模板「放松坐姿」")
        button("放松坐姿").performClick()
        waitForEnabled("微调")
        button("微调").performClick()
        button("左移").performClick()
        button("放大").performClick()
        button("撤销").assertIsEnabled().performClick()
        button("撤销").assertIsEnabled().performClick()
        button("撤销").assertIsNotEnabled()
        button("完成").performClick()
        button("微调").assertExists()
    }

    @Test fun diagnosticsAndAboutReturnToSettings() = launch {
        button("更多").performClick()
        button("性能与诊断").performScrollTo().performClick()
        button("显示性能采样").assertExists()
        button("关闭").performClick()
        button("关于与更新").performScrollTo().performClick()
        button("检查更新").assertExists()
        button("关闭").performClick()
        button("相机设置").assertExists()
    }

}

class FinderUiTest : FinderFixture() {
    @Test fun phoneCalibrationSurvivesCinemaRecipeAndCameraSwitch() = launch {
        fun openCalibration(camera: String) {
            moreAction("镜头模拟")
            waitForEnabled("器材与标定 · $camera")
            button("器材与标定 · $camera").performClick()
            button("标定").performClick()
        }
        fun angle() = ui.onAllNodes(hasSetTextAction())[2]
        openCalibration("后置")
        angle().performTextReplacement("65")
        button("保存并预览").assertIsDisplayed().performClick()
        moreAction("摄影配方")
        waitForEnabled("保存当前设置为配方")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("电影宽幅"))
        button("电影宽幅").performClick()
        waitForUi(10000) { ui.onAllNodesWithText("保存当前设置为配方").fetchSemanticsNodes().isEmpty() }
        openCalibration("后置")
        angle().assertTextContains("65.00")
        button("关闭").performClick()
        button("切前置").performClick()
        openCalibration("前置")
        angle().assertTextContains("")
        angle().performTextReplacement("58")
        button("保存并预览").assertIsDisplayed().performClick()
        button("切后置").performClick()
        button("画幅").performClick()
        button("1:1").performClick()
        button("完成").performClick()
        openCalibration("后置")
        angle().assertTextContains("65.00")
    }

    @Test fun gearFieldsSurviveChangingSections() = launch {
        moreAction("镜头模拟")
        waitForEnabled("器材与标定 · 后置")
        button("器材与标定 · 后置").performClick()
        button("标定").performClick()
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("120")
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("200")
        button("计算手机视场").performClick()
        button("景深与曝光").performClick()
        button("运动主体").assertExists()
        button("标定").performClick()
        ui.onAllNodes(hasSetTextAction())[2].assertTextContains("33.40")
    }

    @Test fun toolsOverlayWithoutChangingViewCoordinates() {
        val measurements = mutableListOf<androidx.compose.ui.unit.IntSize>()
        val height = androidx.compose.runtime.mutableStateOf(54.dp)
        isolated { activity ->
            ui.runOnUiThread {
                activity.setContent {
                    FinderArea(Modifier.size(300.dp,320.dp),54.dp,{
                        Box(Modifier.fillMaxSize().testTag("view").onSizeChanged { measurements.add(it) })
                    },{},{
                        Box(Modifier.fillMaxWidth().height(height.value).testTag("tools"))
                    })
                }
            }
            val original = ui.onNodeWithTag("view").fetchSemanticsNode().boundsInRoot
            for (h in listOf(160,200,54)) {
                ui.runOnIdle { height.value = h.dp }
                val camera = ui.onNodeWithTag("view").fetchSemanticsNode().boundsInRoot
                val tools = ui.onNodeWithTag("tools").fetchSemanticsNode().boundsInRoot
                org.junit.Assert.assertEquals(original,camera)
                org.junit.Assert.assertTrue(tools.top <= camera.bottom + 1f)
                org.junit.Assert.assertTrue(camera.width > 0)
            }
            org.junit.Assert.assertEquals(1,measurements.distinct().size)
        }
    }

    @Test fun localizedLabelAndAdaptiveIcon() {
        val app = RuntimeEnvironment.getApplication()
        org.junit.Assert.assertEquals("照着拍", app.applicationInfo.loadLabel(app.packageManager).toString())
        val icon = app.applicationInfo.loadIcon(app.packageManager)
        org.junit.Assert.assertTrue(icon is android.graphics.drawable.AdaptiveIconDrawable)
        org.junit.Assert.assertNotNull((icon as android.graphics.drawable.AdaptiveIconDrawable).monochrome)
    }

    @Test fun exifRepairsUnknownButPreservesMirrorAndRotation() {
        val file = java.io.File.createTempFile("exif-test", ".jpg", RuntimeEnvironment.getApplication().cacheDir)
        val image = android.graphics.Bitmap.createBitmap(32,24,android.graphics.Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.JPEG,90,it) }
            val tag = androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION
            for (orientation in listOf(0,2,6,8)) {
                androidx.exifinterface.media.ExifInterface(file).apply {
                    setAttribute(tag,orientation.toString())
                    saveAttributes()
                }
                normalizeExif(file)
                org.junit.Assert.assertEquals(maxOf(1,orientation),
                    androidx.exifinterface.media.ExifInterface(file).getAttributeInt(tag,0))
            }
        } finally {
            image.recycle()
            file.delete()
        }
    }
}
