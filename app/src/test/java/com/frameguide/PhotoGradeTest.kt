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

    @Test fun displayTerminatesOnlyAfterBothPreviewAndPhotoClose() {
        var starts = 0
        var stops = 0
        val pool = DisplayPool({ starts++; Any() }, { stops++ })
        val preview = pool.acquire()
        val photo = pool.acquire()
        assertSame(preview,photo)
        pool.release(photo)
        assertEquals(0,stops)
        val next = pool.acquire()
        pool.release(preview)
        assertEquals(0,stops)
        pool.release(next)
        assertEquals(1,starts)
        assertEquals(1,stops)
        val reopened = pool.acquire()
        assertNotSame(preview,reopened)
        pool.release(reopened)
        assertEquals(2,stops)
    }

    @Test fun aTransientReadbackFailureRetriesBeforeLimitedSynchronousFallback() {
        val policy = ThumbnailReadback()
        policy.failed(10)
        assertTrue(policy.async)
        assertFalse(policy.allowed(259))
        assertTrue(policy.allowed(260))
        policy.success()
        policy.failed(400)
        assertTrue(policy.async)
        policy.failed(650)
        assertFalse(policy.async)
        assertTrue(policy.allowed(900))
        assertFalse(policy.allowed(950))
        assertTrue(policy.allowed(1150))
    }
}
