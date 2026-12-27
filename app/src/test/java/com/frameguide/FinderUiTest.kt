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

    @Test @Config(qualifiers = "w320dp-h568dp")
    fun largeTextStillAllowsShutterAndRatioSelection() {
        RuntimeEnvironment.setFontScale(1.6f)
        try {
            launch {
                button("拍照").assertIsDisplayed()
                button("更多").performClick()
                button("16:9").performScrollTo().performClick().assertIsSelected()
                button("关闭").assertIsDisplayed().performClick()
            }
        } finally { RuntimeEnvironment.setFontScale(1f) }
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
