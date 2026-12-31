package com.frameguide

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], manifest = Config.NONE)
class CapturePipelineTest {
    @Test fun recordingMayEndBeforeJpegAndLateCallbacksAreIgnored() {
        for (early in listOf(false,true)) for (valid in listOf(false,true)) {
            val pair = MotionPair()
            val expected = if (valid) MotionPair.Result.MOTION else MotionPair.Result.STILL
            if (early) {
                assertNull(pair.video(valid))
                assertNull(pair.video(!valid))
                assertEquals(expected, pair.photo(true))
            } else {
                assertNull(pair.photo(true))
                assertEquals(expected, pair.video(valid))
            }
            assertNull(pair.video(true))
            assertNull(pair.photo(false))
        }
        val failure = MotionPair()
        assertEquals(MotionPair.Result.FAILED, failure.photo(false))
        assertNull(failure.video(true))
        assertNull(failure.photo(true))
    }

    @Test fun shutterUsesEncoderTimelineAndStaysInsideLastFrame() {
        assertEquals(1_425_000L, shutterUs(1_400_000,25,2_500_000))
        assertEquals(966_666L, shutterUs(1_200_000,0,1_000_000))
        assertEquals(0L, shutterUs(0,-1,0))
    }

    @Test fun bindingDegradesWithoutDroppingAuthorizedAudioOrReusingWrongLens() {
        val spec = ClipSpec(ClipQuality.UHD,60,stabilization = true,audio = true)
        assertTrue(spec.attempts(true).all { it.audio })
        assertFalse(spec.attempts(false).any { it.audio })
        assertEquals(ClipSpec(ClipQuality.HD,audio = true),spec.attempts(true).last())
        assertEquals("59.9fps", measuredRate(599,10000))
        assertEquals("帧率未知", measuredRate(null,20000))
        val plans = PhotoSpec(highRes = true, raw = true, lens = "P:2:4").plans(true)
        assertTrue(plans.any { it.first.raw && !it.first.highRes })
        assertEquals(PhotoSpec() to false, plans.last())
        assertFalse(PhotoSpec(hdr = true).plans(true).any { it.second })
    }

    @Test fun catalogCanBeRestoredByRecipeAndProjectedInBothDirections() {
        assertEquals(12,poseCatalog.size)
        for ((id, example) in poseCatalog) {
            val recipe = Recipe(FrameSettings(),Mode.POSE,Framing.GOLDEN,Gear(),templateId = id)
            assertTrue(recipe.encode().contains("GOLDEN"))
            for (front in listOf(true,false)) {
                val joints = example.pose.projectTo(900,1200,front).first
                assertEquals(33,joints.size)
                assertTrue(coach(joints,joints,.75f,0f).aligned)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            Recipe(FrameSettings(),Mode.POSE,Framing.THIRD,Gear(),templateId = -1000)
        }
    }

    @Test fun goldenGuidanceUsesTheSameCropCoordinatesAsTheOverlay() {
        val mode = Framing.GOLDEN
        assertEquals(.381966f,mode.lines.first(),.00001f)
        assertEquals(.618034f,mode.lines.last(),.00001f)
        for (x in mode.lines) assertTrue(composeTip(listOf(Joint(x,.35f)),mode,0f).aligned)
        assertEquals(mode.lines.last(),composeTip(listOf(Joint(.8f,.35f)),mode,0f).arrow!!.second.x)
        assertTrue(Framing.FREE.lines.isEmpty())
    }

    @Test fun windowsShareRawPixelsAndRespectRotationMirrorAndStrength() {
        val image = Bitmap.createBitmap(120,80,Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.RED)
        Canvas(image).drawRect(60f,0f,120f,80f,Paint().apply { color = Color.BLUE })
        val source = FilterFrames.center(image,false)
        val right = FilterFrames.center(image,true)
        val rotated = FilterFrames.center(image,false,90)
        image.eraseColor(Color.GREEN)
        assertEquals(Color.GREEN,FilterFrames.center(image,false).first())
        image.recycle()
        assertEquals(Color.RED,source.first())
        assertEquals(Color.BLUE,right.first())
        assertEquals(Color.BLUE,rotated.last())
        val colors = LutEntry.defaults.keys.map {
            val lut = CubeLut.preset(it)
            val tile = FilterFrames.tile(source,lut,1f)
            try {
                assertEquals(lut.color(Color.RED,1f),tile.getPixel(4,4))
                lut.color(0xff958263.toInt(),1f)
            } finally { tile.recycle() }
        }
        assertEquals(LutEntry.defaults.size,colors.toSet().size)
        val original = FilterFrames.tile(source,CubeLut.preset("mono"),0f)
        assertEquals(Color.RED,original.getPixel(4,4))
        original.recycle()
    }

    @Test fun onlyVisibleWindowsReceiveCurrentSessionAndPauseClearsPixels() = runBlocking {
        val feed = FilterFrames()
        val first = Any()
        val second = Any()
        var reads = 0
        fun publish(key: Any) = feed.sample(key) {
            reads++
            IntArray(FilterFrames.SIDE * FilterFrames.SIDE) { Color.GREEN }
        }
        feed.connect(first)
        publish(first)
        assertEquals(0,reads)
        val subscription = launch(start = CoroutineStart.UNDISPATCHED) { feed.frame.collect {} }
        publish(first)
        publish(first)
        assertEquals(1,reads)
        assertNotNull(feed.frame.value)
        feed.connect(second)
        publish(first)
        assertNull(feed.frame.value)
        publish(second)
        feed.disconnect(first)
        assertEquals(2,reads)
        assertNotNull(feed.frame.value)
        feed.disconnect(second)
        assertNull(feed.frame.value)
        subscription.cancelAndJoin()
    }

    @Test fun sampledPeakIncludesTransientAllocations() {
        GradeProbe.clear()
        var value = 46
        val sample = GradeProbe.Sample { value }
        value = 167
        sample.observe()
        value = 52
        sample.finish(4032,3024,"cpu")
        assertTrue(GradeProbe.csv().trim().endsWith(",46,167,52"))
        GradeProbe.clear()
    }

    @Test fun twelveMegapixelPhotoUsesInPlaceStrips() {
        assertFalse(PhotoGrade.withinBudget(4032,3024))
        assertTrue(PhotoGrade.withinBudget(1920,1080))
        val image = Bitmap.createBitmap(4032,3024,Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.RED)
        val grade = Grade(CubeLut.preset("mono"),1f)
        // 仅用于记录宿主 JVM 的采样值。没有 /proc 的桌面平台仍执行像素校验。
        val status = File("/proc/self/status")
        fun rss() = if (!status.canRead()) 0L else status.useLines { lines ->
            lines.first { it.startsWith("VmRSS:") }.filter { it.isDigit() }.toLong()
        }
        val baseline = rss()
        val peak = AtomicLong(baseline)
        val monitor = thread(isDaemon = true) {
            try {
                while (!Thread.currentThread().isInterrupted) {
                    peak.updateAndGet { maxOf(it,rss()) }
                    Thread.sleep(30)
                }
            } catch (_: InterruptedException) { }
        }
        try {
            val start = System.nanoTime()
            assertSame(image,applyGrade(image,grade))
            val ms = (System.nanoTime()-start)/1_000_000
            println("HOST_12MP ms=$ms rss_before_kib=$baseline rss_peak_kib=${peak.get()}")
            assertEquals(grade.lut.color(Color.RED,1f),image.getPixel(4031,3023))
        } finally {
            monitor.interrupt()
            monitor.join()
            image.recycle()
        }
    }
}
