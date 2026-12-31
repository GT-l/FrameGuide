package com.frameguide

import android.graphics.Bitmap
import android.graphics.Color
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], manifest = Config.NONE)
class FilterPreviewTest {
    @Test fun zeroStrengthCompareAndResetPixels() = runBlocking {
        val n = FilterFrames.SIDE
        val source = IntArray(n*n) { i -> Color.rgb(i % n, i / n, 255 - i % n) }
        val cube = CubeLut.preset("mono")
        val state = kotlinx.coroutines.coroutineScope {
            ColorState(org.robolectric.RuntimeEnvironment.getApplication(), this) { error(it) }.also {
                it.select(LutEntry.make("mono","黑白","内置",cube))
            }
        }
        val selected = requireNotNull(state.grade).lut
        val worker = ThumbnailColorizer(selected)
        fun pixels(bitmap: Bitmap) = IntArray(source.size).also {
            try { bitmap.getPixels(it,0,n,0,0,n,n) } finally { bitmap.recycle() }
        }
        fun checkFrame(expectedPreview: IntArray, expectedPhoto: IntArray = expectedPreview) {
            val live = state.preview
            val tile = if (live == null) ThumbnailColorizer(null).tile(source,1f)
                else (if (live.lut === selected) worker
                    else ThumbnailColorizer(live.lut)).tile(source,live.strength,live.tone)
            assertArrayEquals("thumbnail", expectedPreview, pixels(tile))
            val image = Bitmap.createBitmap(source,n,n,Bitmap.Config.ARGB_8888)
            val result = state.grade?.let { applyGrade(image,it) } ?: image
            if (result !== image) image.recycle()
            assertArrayEquals("photo", expectedPhoto, pixels(result))
        }
        val mono = IntArray(source.size) { cube.color(source[it],1f) }
        assertFalse(source.contentEquals(mono))
        checkFrame(mono)
        state.comparing = true
        checkFrame(source,mono)
        state.comparing = false
        state.strength = 0f
        checkFrame(source)
        val manual = Develop(brightness = .5f, warmth = .25f)
        val adjusted = IntArray(source.size) { manual.color(source[it]) }
        assertFalse(source.contentEquals(adjusted))
        state.tone = manual
        checkFrame(adjusted)
        state.comparing = true
        checkFrame(source,adjusted)
        state.reset()
        assertNull(state.preview)
        assertNull(state.grade)
        assertFalse(state.comparing)
        checkFrame(source)
        state.tone = manual
        checkFrame(adjusted)
        state.reset()
        checkFrame(source)
    }

    @Test fun pacingIncreasesQualityAndAdaptsToLoadWithoutQueueing() {
        val pacing = FilterPacing()
        assertEquals(192, FilterFrames.SIDE)
        assertEquals(67L, pacing.interval(5))
        pacing.consumer(25)
        assertEquals(150L, pacing.interval(8))
        pacing.producer(60)
        assertEquals(240L, pacing.interval(8))
        repeat(20) { pacing.consumer(1); pacing.producer(1) }
        assertEquals(67L, pacing.interval(8))
        pacing.producer(10000)
        assertEquals(250L, pacing.interval(8))
        pacing.reset()
        assertEquals(67L, pacing.interval(8))
    }

    @Test fun rgbaReadbackMatchesBitmapCenterAtEveryQuarterTurn() {
        val n = FilterFrames.SIDE
        val pixels = IntArray(n*n) { i ->
            Color.rgb(i % n, i / n, (i + i/n) % 255)
        }
        val image = Bitmap.createBitmap(pixels, n, n, Bitmap.Config.ARGB_8888)
        // 像 GLES glReadPixels：最下面一行先出现，通道顺序为 R,G,B,A。
        val buffer = ByteBuffer.allocateDirect(n*n*4)
        for (y in n-1 downTo 0) for (x in 0 until n) {
            val p = pixels[y*n+x]
            buffer.put(Color.red(p).toByte()); buffer.put(Color.green(p).toByte())
            buffer.put(Color.blue(p).toByte()); buffer.put(255.toByte())
        }
        buffer.rewind()
        try {
            for (rotation in listOf(0,90,180,270)) for (mirror in listOf(false,true)) {
                val expected = FilterFrames.center(image, mirror, rotation)
                assertArrayEquals(expected,FilterFrames.fromRgba(buffer,mirror,rotation))
            }
        } finally { image.recycle() }
    }

    @Test fun cachedLutIsExactEvenWithCollisionsAndStrengthChanges() {
        val n = FilterFrames.SIDE
        val source = IntArray(n*n) { i -> 0xff000000.toInt() or ((i * -1640531527) and 0xffffff) }
        val cube = CubeLut.preset("cinema")
        val worker = ThumbnailColorizer(cube)
        for (strength in listOf(1f,.37f,0f,1f,.91f)) {
            val bitmap = worker.tile(source,strength)
            val actual = IntArray(source.size)
            try {
                bitmap.getPixels(actual,0,n,0,0,n,n)
                assertArrayEquals(IntArray(source.size) { cube.color(source[it],strength) },actual)
            } finally { bitmap.recycle() }
        }
    }

    @Test fun noPollingWithoutSubscriberAndFailedReadbackDoesNotErasePreviousFrame() = runBlocking {
        var now = 1000L
        val feed = FilterFrames { now }
        val key = Any()
        feed.connect(key)
        var reads = 0
        val px = IntArray(FilterFrames.SIDE*FilterFrames.SIDE) { Color.RED }
        feed.sample(key) { reads++; px }
        assertEquals(0,reads)
        val collector = launch(start=CoroutineStart.UNDISPATCHED) { feed.frame.collect {} }
        feed.sample(key) { reads++; px }
        assertSame(px,feed.frame.value)
        now += 50
        feed.sample(key) { reads++; null }
        assertEquals(1,reads)
        now += 20
        feed.sample(key) { reads++; null }
        assertEquals(2,reads)
        assertSame(px,feed.frame.value)
        val generation = feed.generation
        feed.connect(Any())
        feed.recordWork(generation,10000)
        assertNull(feed.frame.value)
        feed.sample(key) { reads++; px }
        assertEquals(2,reads)
        collector.cancelAndJoin()
    }
}
