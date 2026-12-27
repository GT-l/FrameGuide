package com.frameguide

import android.Manifest
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp")
class FinderUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    private fun launch(block: () -> Unit) {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.CAMERA)
        ActivityScenario.launch(MainActivity::class.java).use { block() }
    }
    private fun button(text: String) = ui.onNodeWithText(text)
    @Test fun noPermissionStillAllowsTemplates() = launch {
        button("拍照").assertIsNotEnabled()
        button("开启相机").assertIsDisplayed()
        button("模板").performClick()
        button("示例 · 自然站姿").performClick()
        button("镜像").performClick()
        button("撤销").assertIsEnabled().performClick()
        button("撤销").assertIsNotEnabled()
        button("保存模板").performScrollTo().performClick()
        button("保存到模板库").assertExists()
        button("关闭").performClick()
        button("导入").performClick()
        button("选择照片").assertExists()
    }

    @Test fun cameraModesAndCalibrationOpen() = launch {
        button("复刻").performClick()
        button("锁定无人背景").assertIsNotEnabled()
        button("镜头").performClick()
        button("器材与标定 · 后置").performClick()
        button("镜头与标定").assertExists()
        button("关闭").performClick()
        button("切前置").performClick()
        button("器材与标定 · 前置").assertExists()
    }

    @Test @Config(qualifiers = "w568dp-h320dp-land")
    fun compactLandscapeCanDismissSettings() = launch {
        button("更多").assertIsDisplayed().performClick()
        button("关闭").assertIsDisplayed().performClick()
        button("拍照").assertIsDisplayed().assertIsNotEnabled()
    }
}
