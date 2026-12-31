package com.frameguide

import android.graphics.Bitmap
import androidx.compose.ui.unit.IntSize
import com.google.mediapipe.framework.image.MPImage
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReviewRegressionTest {
    @get:Rule val dir = TemporaryFolder()
    private val crop = Shot(FrameGeometry(1f,.2f),PhotoOutput.CROP,Grade(CubeLut.preset("film"),.7f))

    @Test fun failedCropNeverPublishesOriginalWithoutConsent() {
        for (failure in listOf(IOException(), IllegalStateException("too large", OutOfMemoryError()))) {
            for (live in listOf(true,false)) {
                val attempts = mutableListOf<PhotoOutput>()
                var held = 0
                val result = savePhoto(crop,false,live,null,false,
                    publish = { shot,_ -> attempts.add(shot.output); throw failure },
                    saveVideo = { error("unexpected MP4") }, recover = { held++; true })
                assertEquals(listOf(PhotoOutput.CROP),attempts)
                assertEquals(1,held)
                assertTrue(result.contains("暂存"))
            }
        }
    }

    @Test fun distinguishMissingSegmentFromFailedContainer() {
        fun result(media: LiveMedia?) = savePhoto(crop,false,true,media,false,
            publish = { _, _ -> 1 }, saveVideo = { error("unexpected MP4") }, recover = { false })
        assertTrue(result(null).contains("预录"))
        assertTrue(result(LiveMedia(null, File("clip.mp4"))).contains("封装失败"))
    }

    @Test fun independentVideoRequiresExplicitSelection() {
        val media = LiveMedia(File("live.jpg"),File("live.mp4"))
        for (allow in listOf(true,false)) {
            var videos = 0
            val result = savePhoto(crop,false,true,media,allow,
                publish = { shot, motion ->
                    assertEquals(PhotoOutput.BOTH,shot.output)
                    assertEquals(media.motion,motion)
                    2
                },saveVideo = { videos++; true }, recover = { error("unexpected recovery") })
            assertTrue(result.contains("MP.jpg") && result.contains("静态"))
            assertEquals(if (allow) 1 else 0,videos)
            assertEquals(allow,result.contains("另存短片"))
        }
    }

    @Test fun recoverPrivateJpegWithOriginalGeometryAndLutOnce() {
        val source = dir.newFile("shot-1.jpg").apply { writeText("private") }
        assertTrue(PendingPhotos.keep(dir.root,source,crop))
        assertFalse(source.exists())
        val held = PendingPhotos.list(dir.root).single()
        assertEquals("private",held.readText())
        val shot = PendingPhotos.read(held)
        assertEquals(crop.geometry,shot.geometry)
        assertEquals(PhotoOutput.CROP,shot.output)
        assertEquals(crop.grade!!.strength,shot.grade!!.strength)
        assertArrayEquals(crop.grade.lut.data,shot.grade.lut.data,0f)
        assertThrows(IOException::class.java) { PendingPhotos.resolve(held) { throw IOException() } }
        assertEquals(held,PendingPhotos.list(dir.root).single())
        PendingPhotos.resolve(held) {
            assertThrows(IllegalStateException::class.java) { PendingPhotos.resolve(held) {} }
        }
        assertTrue(PendingPhotos.list(dir.root).isEmpty())
        assertFalse(held.exists())
        assertThrows(IllegalStateException::class.java) { PendingPhotos.resolve(held) {} }
    }

    @Test fun expiryRemovesPhotoAndSettingsTogether() {
        val file = dir.newFile("shot-2.jpg")
        assertTrue(PendingPhotos.keep(dir.root,file,crop))
        val held = PendingPhotos.list(dir.root).single()
        assertTrue(PendingPhotos.list(dir.root,held.lastModified()+PendingPhotos.TTL).isEmpty())
        assertTrue(held.parentFile!!.listFiles()!!.isEmpty())
    }

    @Test fun missingWristsAndAnklesExplainWhySelfieIsWaiting() {
        for (seconds in listOf(3,5)) for (index in listOf(15,16,27,28)) {
            val studio = Studio().apply {
                ready = true
                viewport = IntSize(300,450)
                load(preset(false),null,STANDING)
                this.seconds = seconds
            }
            val pose = studio.mapped!!.first
            val missing = pose.mapIndexed { i,p -> if (i == index) p.copy(confidence = 0f) else p }
            for (time in 100L..8000L step 100L) studio.updateAt(missing,time)
            assertEquals(CapturePhase.ADJUST,studio.phase)
            assertNull(studio.countdown)
            assertTrue(studio.selfieHint!!.contains(if (index < 20) "手腕" else "脚踝"))
            for (time in 8100L..9400L step 100L) studio.updateAt(pose,time)
            assertNull(studio.selfieHint)
            assertEquals(seconds,studio.countdown)
            studio.updateAt(missing,9500)
            assertNull(studio.countdown)
            assertEquals(0,studio.seconds)
        }
    }

    @Test fun staleSceneCannotAdvertiseReadyBetweenCallbacks() {
        val s = Studio().apply { ready=true; select(Mode.SCENE); lock(true) }
        s.scene = Alignment(null,"ok",listOf(Joint(0f,0f)),matched=true)
        for (t in 0L..600L step 100L) s.updateAt(emptyList(),t)
        assertTrue(s.canShootNow)
        s.updateAt(emptyList(),1000)
        s.scene = null
        assertFalse(s.canShootNow)
    }

    @Test fun gpuFailureKeepsBitmapAliveDuringCpuRetry() {
        for (failure in listOf(IllegalStateException(), OutOfMemoryError(), UnsatisfiedLinkError())) {
            verifyCpuRetry(failure)
        }
    }

    private fun verifyCpuRetry(failure: Throwable) {
        val bitmap = Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888)
        var first: MPImage? = null
        val result = detectWithFallback<Int>(bitmap,detect = {
            first = it
            throw failure
        },retry = { image, _ ->
            assertSame(first,image)
            assertFalse(bitmap.isRecycled)
            image.width
        })
        assertEquals(16,result)
        assertTrue(bitmap.isRecycled)
    }

    @Test fun staleFocusResultsDoNotOverrideNewTapAtSamePoint() {
        val rig = CameraRig()
        val detach = rig.attach(RigLimits(canFocus = true),{},{},{},{ _,_ -> true })
        rig.focus(.25f,.5f)
        val previous = rig.focusMark
        rig.focus(.25f,.5f)
        rig.focusSettled(previous,true)
        assertTrue(rig.focusing)
        rig.focusSettled(rig.focusMark,false)
        assertEquals(false,rig.focusMark?.success)
        detach()
        assertNull(rig.focusMark)
    }

    @Test fun cameraRebindDoesNotUnlockAStillBeingSaved() {
        val studio = Studio().apply { ready = true }
        var accepted = 0
        var ticket = 0L
        fun press() = studio.manualShot { accepted++; ticket = checkNotNull(studio.captures.begin()) }
        press()
        repeat(25) {
            studio.disconnect()
            studio.ready = true
            press()
        }
        assertEquals(1,accepted)
        studio.captures.finish(ticket)
        press()
        assertEquals(2,accepted)
    }

    @Test fun failedMotionWriteNeverSilentlyReplacesCropWithFullStaticFrame() {
        var written: PhotoOutput? = null
        val media = LiveMedia(File("motion.jpg"), File("movie.mp4"))
        val status = savePhoto(crop,false,true,media,false,
            publish = { shot,motion ->
                if (motion != null) throw IOException("media store rejected motion")
                written = shot.output
                1
            }, saveVideo = { error("no companion requested") }, recover = { false })
        assertEquals(PhotoOutput.CROP,written)
        assertTrue(status.contains("静态"))
        assertFalse(status.contains("已保留原图"))
    }

    @Test fun failedSingleOriginalDoesNotAttemptTheExactSameWriteTwice() {
        var attempts = 0
        val status = savePhoto(crop.copy(output = PhotoOutput.ORIGINAL),false,false,null,false,
            publish = { _,_ -> attempts++; throw IOException("full") },
            saveVideo = { false },recover = { true })
        assertEquals(1,attempts)
        assertTrue(status.contains("暂存"))
    }

    @Test fun pendingListExcludesDirectories() {
        val folder = dir.newFolder("pending-photos")
        File(folder,"shot-folder.jpg").mkdir()
        assertTrue(PendingPhotos.list(dir.root).isEmpty())
    }
}
