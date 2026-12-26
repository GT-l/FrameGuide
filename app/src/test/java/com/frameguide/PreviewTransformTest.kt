package com.frameguide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** FG-101：PreviewTransform 纯几何映射。覆盖四角、中心、旋转四方向、镜像、极端宽高比与逆变换。 */
class PreviewTransformTest {

    private fun assertPoint(expected: NormPoint, actual: NormPoint, eps: Float = 1e-4f) {
        assertEquals("x", expected.x, actual.x, eps)
        assertEquals("y", expected.y, actual.y, eps)
    }

    @Test
    fun fillCropsWideImageIntoNarrowView() {
        // 400x300 填进 400x600 竖屏：按高放大 2 倍（800x600），左右各裁掉 200px
        val t = PreviewTransform(400, 300, 400, 600, mode = FitMode.FILL)
        assertPoint(NormPoint(.5f, .5f), t.toView(NormPoint(.5f, .5f)))
        assertPoint(NormPoint(-.5f, 0f), t.toView(NormPoint(0f, 0f)))
        assertPoint(NormPoint(1.5f, 1f), t.toView(NormPoint(1f, 1f)))
        assertPoint(NormPoint(0f, .5f), t.toView(NormPoint(.25f, .5f))) // 图像左侧 1/4 正好落在预览左边
        assertTrue(t.isInsideImage(NormPoint(.5f, .5f)))
        assertTrue(t.isInsideImage(NormPoint(0f, 0f))) // 预览左上角对应图像 (0.25, 0)
        // 图像最左侧 1/4 被居中裁掉：它的归一化预览 x 落在 [0,1] 之外
        assertTrue(t.toView(NormPoint(0f, .5f)).x < 0f)
        assertTrue(t.toView(NormPoint(1f, .5f)).x > 1f)
    }

    @Test
    fun fitLetterboxesImage() {
        val t = PreviewTransform(400, 300, 400, 600, mode = FitMode.FIT)
        assertPoint(NormPoint(0f, .25f), t.toView(NormPoint(0f, 0f)))
        assertPoint(NormPoint(1f, .75f), t.toView(NormPoint(1f, 1f)))
        assertPoint(NormPoint(.5f, .5f), t.toView(NormPoint(.5f, .5f)))
        // 上下各留 150px 空白
        assertFalse(t.isInsideImage(NormPoint(.5f, .1f)))
        assertTrue(t.isInsideImage(NormPoint(.5f, .25f)))
    }

    @Test
    fun rotation90MapsCornersClockwise() {
        // 400x300 顺时针转 90° 后方向图 300x400，预览同尺寸
        val t = PreviewTransform(400, 300, 300, 400, rotationDegrees = 90)
        assertPoint(NormPoint(1f, 0f), t.toView(NormPoint(0f, 0f)))
        assertPoint(NormPoint(1f, 1f), t.toView(NormPoint(1f, 0f)))
        assertPoint(NormPoint(0f, 1f), t.toView(NormPoint(1f, 1f)))
        assertPoint(NormPoint(0f, 0f), t.toView(NormPoint(0f, 1f)))
    }

    @Test
    fun rotation180And270MapCorners() {
        val t180 = PreviewTransform(400, 300, 400, 300, rotationDegrees = 180)
        assertPoint(NormPoint(1f, 1f), t180.toView(NormPoint(0f, 0f)))
        assertPoint(NormPoint(0f, 0f), t180.toView(NormPoint(1f, 1f)))
        // 270° = 逆时针 90°：上边转到左边
        val t270 = PreviewTransform(400, 300, 300, 400, rotationDegrees = 270)
        assertPoint(NormPoint(0f, 1f), t270.toView(NormPoint(0f, 0f))) // 左上 → 左下
        assertPoint(NormPoint(0f, 0f), t270.toView(NormPoint(1f, 0f))) // 右上 → 左上
        assertPoint(NormPoint(1f, 0f), t270.toView(NormPoint(1f, 1f))) // 右下 → 右上
        assertPoint(NormPoint(1f, 1f), t270.toView(NormPoint(0f, 1f))) // 左下 → 右下
    }

    @Test
    fun rotation90FillCropsVertically() {
        // 400x300 转 90° 成 300x400，放进 300x300：按高适配后上下各裁 50px
        val t = PreviewTransform(400, 300, 300, 300, rotationDegrees = 90, mode = FitMode.FILL)
        val topLeft = t.toView(NormPoint(0f, 0f)) // → 方向图 (300, 0)，在 300x300 预览里正好贴右边缘
        assertEquals(1f, topLeft.x, 1e-4f)
        assertEquals(-50f / 300f, topLeft.y, 1e-4f)
    }

    @Test
    fun rotationNormalisesAngles() {
        assertEquals(270, PreviewTransform(100, 100, 100, 100, rotationDegrees = -90).rotation)
        assertEquals(90, PreviewTransform(100, 100, 100, 100, rotationDegrees = 450).rotation)
        assertEquals(0, PreviewTransform(100, 100, 100, 100, rotationDegrees = 44).rotation)
        assertEquals(180, PreviewTransform(100, 100, 100, 100, rotationDegrees = 200).rotation)
    }

    @Test
    fun mirrorFlipsHorizontallyAndTwiceRestores() {
        val plain = PreviewTransform(400, 300, 300, 400, rotationDegrees = 90)
        val mirrored = PreviewTransform(400, 300, 300, 400, rotationDegrees = 90, mirror = true)
        val p = NormPoint(.2f, .7f)
        val a = plain.toView(p)
        val b = mirrored.toView(p)
        assertEquals(1f - a.x, b.x, 1e-5f)
        assertEquals(a.y, b.y, 1e-5f)
        // 镜像两次（对镜像结果再做一次同样的翻转）回到原位
        val twice = NormPoint(1f - b.x, b.y)
        assertPoint(a, twice)
    }

    @Test
    fun mirrorInverseStillReturnsToOrigin() {
        val t = PreviewTransform(300, 700, 500, 500, rotationDegrees = 270, mirror = true, mode = FitMode.FILL)
        val p = NormPoint(.2f, .7f)
        val back = t.toImage(t.toView(p))
        assertPoint(p, back)
    }

    @Test
    fun roundTripWithinOnePixelAcrossModesAndRotations() {
        val sizes = listOf(
            Triple(400, 300, 400 to 600),
            Triple(300, 400, 600 to 300),
            Triple(1920, 1080, 1080 to 2340),
            Triple(1080, 2340, 1080 to 1920),
            Triple(10000, 10, 100 to 1000),
            Triple(7, 9999, 333 to 777)
        )
        val samples = listOf(0f, .13f, .5f, .87f, 1f)
        for ((w, h, view) in sizes) {
            for (rot in listOf(0, 90, 180, 270)) {
                for (mode in FitMode.values()) {
                    for (mirror in listOf(false, true)) {
                        val t = PreviewTransform(w, h, view.first, view.second, rot, mirror, mode)
                        for (u in samples) for (v in samples) {
                            val p = NormPoint(u, v)
                            val back = t.toImage(t.toView(p))
                            assertTrue(
                                "x err ${abs(back.x - u) * w}px @ ${w}x$h rot$rot $mode mirror=$mirror p=$p",
                                abs(back.x - u) * w < 1f
                            )
                            assertTrue(
                                "y err ${abs(back.y - v) * h}px @ ${w}x$h rot$rot $mode mirror=$mirror p=$p",
                                abs(back.y - v) * h < 1f
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun extremeAspectRatioStaysFinite() {
        val t = PreviewTransform(10000, 10, 100, 1000, rotationDegrees = 90, mode = FitMode.FILL)
        val p = t.toView(NormPoint(.5f, .5f))
        assertEquals(.5f, p.x, 1e-4f)
        assertEquals(.5f, p.y, 1e-4f)
        assertFalse(p.x.isNaN() || p.y.isNaN())
        assertTrue(p.x.isFinite() && p.y.isFinite())
    }
}
