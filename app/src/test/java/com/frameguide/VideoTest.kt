package com.frameguide

import android.provider.MediaStore
import androidx.camera.core.CameraEffect
import androidx.camera.video.VideoRecordEvent.Finalize
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoTest {
    @Test fun stopBeforeStartRejectsLateEventsAndDoubleTaps() {
        val clip = ClipState()
        assertFalse(clip.stop())
        assertTrue(clip.begin())
        assertFalse(clip.begin())
        assertTrue(clip.stop())
        clip.started()
        clip.tick(2_000_000_000L)
        assertEquals(ClipPhase.FINISHING,clip.phase)
        assertEquals(0L,clip.seconds)
        assertFalse(clip.stop())
        assertFalse(clip.begin())
        clip.finish()
        assertFalse(clip.busy)
        clip.started()
        assertEquals(ClipPhase.IDLE,clip.phase)
    }

    @Test fun elapsedTimeUsesEncoderClockAndResetsOnNextRecording() {
        val clip = ClipState()
        clip.begin()
        clip.started()
        clip.tick(65_900_000_000)
        clip.tick(43_000_000_000)
        assertEquals("停止 01:05",clipLabel(clip.phase,clip.seconds))
        clip.stop()
        clip.finish()
        assertTrue(clip.begin())
        assertEquals(0L,clip.seconds)
    }

    @Test fun onlyFinalizedFileIsReportedSaved() {
        assertTrue(videoResult(Finalize.ERROR_NONE,true).contains("已保存"))
        assertFalse(videoResult(Finalize.ERROR_NONE,false).contains("已保存"))
        assertTrue(videoResult(Finalize.ERROR_ENCODING_FAILED,true).contains("降低规格"))
        for (error in listOf(Finalize.ERROR_NO_VALID_DATA,Finalize.ERROR_ENCODING_FAILED,
            Finalize.ERROR_SOURCE_INACTIVE,Finalize.ERROR_INSUFFICIENT_STORAGE)) {
            assertFalse(videoResult(error,true).contains("已保存"))
        }
    }

    @Test fun videoEffectTargetsBothOutputsAndPhotoOnlyTargetsPreview() {
        val grade = Grade(CubeLut.preset("film"),.6f)
        val video = LutPreview(grade,video = true) {}
        val photo = LutPreview(grade) {}
        try {
            assertEquals(CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE,video.effect.targets)
            assertEquals(CameraEffect.PREVIEW,photo.effect.targets)
        } finally {
            video.close()
            photo.close()
        }
    }

    @Test fun specLabelReflectsChoices() {
        assertEquals("1080p · 30fps · 静音",ClipSpec().label)
        assertEquals("4K · 60fps · 防抖 · 有声",
            ClipSpec(ClipQuality.UHD,60,stabilization = true,audio = true).label)
    }

    @Test fun galleryDestinationIsVideoOnly() {
        val values = videoValues(1234)
        assertEquals("FrameGuide_1234.mp4",values.getAsString(MediaStore.Video.Media.DISPLAY_NAME))
        assertEquals("video/mp4",values.getAsString(MediaStore.Video.Media.MIME_TYPE))
        assertEquals("Movies/FrameGuide",values.getAsString(MediaStore.Video.Media.RELATIVE_PATH))
    }

    @Test fun microphoneToggleKeepsSurfaceConfigurationAndRecoveryLabelsRequireEvidence() {
        val spec = ClipSpec(ClipQuality.UHD,60,true)
        assertEquals(spec.videoBinding(),spec.copy(audio = true).videoBinding())
        assertNotEquals(spec.videoBinding(),spec.copy(fps = 30).videoBinding())
        assertNotEquals(spec.videoBinding(),spec.copy(stabilization = false).videoBinding())
        for (code in listOf(Finalize.ERROR_INSUFFICIENT_STORAGE,Finalize.ERROR_SOURCE_INACTIVE)) {
            assertTrue(verifiedResult(code,true).contains("部分视频"))
            assertFalse(verifiedResult(code,false).contains("保留"))
        }
        assertFalse(verifiedResult(Finalize.ERROR_NONE,false).contains("已保存"))
        assertFalse(verifiedResult(Finalize.ERROR_NO_VALID_DATA,true).contains("保留"))
    }
}
