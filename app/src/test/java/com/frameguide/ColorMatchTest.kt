package com.frameguide

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ColorMatchTest {
    private fun profile(rgb: (Int) -> Int) = ColorProfile.Stats().apply {
        repeat(256) { add(rgb(it)) }
    }.finish()
    private fun gray(i: Int) = Color.rgb(i,i,i)
    private fun warm(i: Int) = Color.rgb(i+32,i+8,i-16)

    @Test fun sameImagePreservesColorsAndAlpha() {
        val ref = profile { warm(25+it/2) }
        val lut = ref.match(ref)
        for (px in listOf(Color.WHITE,Color.BLACK,Color.GREEN,0x7e42aa8a,0x00ccccff))
            assertEquals(px,lut.color(px,1f))
    }

    @Test fun littleInformationIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { profile { Color.TRANSPARENT } }
        assertThrows(IllegalArgumentException::class.java) { profile { gray(133) } }
    }

    @Test fun lowContrastMatchingRespectsTheSamplingThreshold() {
        fun scene(span: Int) = profile { gray(if (it < 128) 100 else 100 + span) }
        assertThrows(IllegalArgumentException::class.java) { scene(12) }
        val target = profile(::gray)
        for (span in listOf(13,15,19,20)) {
            val source = scene(span)
            val lut = source.match(target)
            assertTrue(lut.data.all { it in 0f..1f })
            val ramp = (0..255).map { Color.red(lut.color(gray(it),1f)) }
            assertEquals(0,ramp.first())
            assertEquals(255,ramp.last())
            assertTrue(ramp.zipWithNext().all { (a,b) -> a <= b })
            assertEquals(gray(100),source.match(source).color(gray(100),1f))
        }
    }

    @Test fun matchShiftsMidtonesAndProtectsEndpoints() {
        val source = profile { gray(it/2+32) }
        val lut = source.match(profile { warm(it/2+64) })
        val mid = lut.color(gray(96),1f)
        assertTrue(Color.red(mid) > Color.green(mid) && Color.green(mid) > Color.blue(mid))
        assertTrue(Color.green(mid) > 110)
        assertEquals(gray(96),lut.color(gray(96),0f))
        assertEquals(Color.WHITE,lut.color(Color.WHITE,1f))
        assertEquals(Color.BLACK,lut.color(Color.BLACK,1f))
    }

    @Test fun extremeQuantilesRemainMonotoneAndBounded() {
        val low = profile { gray(if (it < 180) 0 else 255) }
        val high = profile { gray(if (it < 40) 0 else 255) }
        for (lut in listOf(low.match(high),high.match(low))) {
            assertTrue(lut.data.all { it in 0f..1f })
            val ramp = (0..255).map { Color.red(lut.color(gray(it),1f)) }
            assertTrue(ramp.zipWithNext().all { (a,b) -> a <= b })
        }
    }

    @Test fun mirroredCropSamplesOnlyVisibleSide() {
        val image = Bitmap.createBitmap(128,64,Bitmap.Config.ARGB_8888)
        try {
            for (x in 0..127) for (y in 0..63)
                image.setPixel(x,y,if (x < 64) gray(60+y*2) else warm(60+y*2))
            val left = ColorProfile.sample(image,FrameGeometry(1f,0f))
            val right = ColorProfile.sample(image,FrameGeometry(1f,0f),true)
            val px = left.match(right).color(gray(110),1f)
            assertTrue(Color.red(px) > Color.blue(px)+20)
        } finally { image.recycle() }
    }

    @Test fun generatedNeutralTableReopensAndPreservesMonochrome() {
        val ctx = RuntimeEnvironment.getApplication()
        val lut = profile { warm(it/2+40) }.match(profile(::gray))
        val (entry,_) = LutStore(ctx).addMatch(lut)
        assertEquals("参考配色",entry.category)
        val saved = LutStore(ctx).load(entry)
        assertArrayEquals(lut.data,saved.data,0f)
        val out = saved.color(Color.CYAN,1f)
        assertEquals(Color.red(out),Color.blue(out))
        assertEquals(Color.red(out),Color.green(out))
        LutStore(ctx).remove(entry)
    }
}
