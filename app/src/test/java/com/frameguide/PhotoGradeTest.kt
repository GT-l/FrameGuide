package com.frameguide

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class PhotoGradeTest {
    @Test fun zeroStrengthKeepsTheOriginalInstance() {
        val image = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        try {
            assertSame(image, applyGrade(image, Grade(CubeLut.preset("film"), 0f)))
        } finally { image.recycle() }
    }

    @Test fun resultMatchesTheLutWithOrWithoutGpu() {
        val image = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.RED)
        val lut = CubeLut.preset("mono")
        val expected = lut.color(Color.RED, 1f)
        val out = applyGrade(image, Grade(lut, 1f))
        try {
            val actual = out.getPixel(8, 8)
            assertEquals(Color.red(expected).toFloat(), Color.red(actual).toFloat(), 6f)
            assertEquals(Color.green(expected).toFloat(), Color.green(actual).toFloat(), 6f)
            assertEquals(Color.blue(expected).toFloat(), Color.blue(actual).toFloat(), 6f)
        } finally {
            if (out !== image) out.recycle()
            image.recycle()
        }
    }
}
