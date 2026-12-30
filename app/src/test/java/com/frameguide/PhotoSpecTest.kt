package com.frameguide

import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class PhotoSpecTest {
    @Test fun defaultSpecKeepsOriginalBehaviour() {
        val spec = PhotoSpec()
        assertFalse(spec.highRes)
        assertFalse(spec.raw)
        assertFalse(spec.hdr)
        assertEquals("", spec.lens)
        assertEquals(ImageCapture.OUTPUT_FORMAT_JPEG, PhotoCapability.capture(spec).outputFormat)
    }

    @Test fun rawWinsOverHdr() {
        val spec = PhotoSpec(raw = true, hdr = true).normalized()
        assertTrue(spec.raw)
        assertFalse(spec.hdr)
        assertEquals(ImageCapture.OUTPUT_FORMAT_RAW_JPEG, PhotoCapability.capture(spec).outputFormat)
    }

    @Test fun hdrUsesUltraHdrOutput() {
        assertEquals(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR,
            PhotoCapability.capture(PhotoSpec(hdr = true)).outputFormat)
    }

    @Test fun highResAsksForHighestAvailableResolution() {
        val selector = checkNotNull(PhotoCapability.capture(PhotoSpec(highRes = true)).resolutionSelector)
        assertNotNull(selector)
        assertEquals(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY, selector.resolutionStrategy)
        assertEquals(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE, selector.allowedResolutionMode)
    }

    @Test fun highQualityStaticDoesNotChangeLiveOrDefaultStrategy() {
        val spec = PhotoSpec(highRes = true)
        assertEquals(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY,PhotoCapability.capture(spec).captureMode)
        assertEquals(98,PhotoCapability.capture(spec).jpegQuality)
        for (other in listOf(PhotoCapability.capture(spec,true),PhotoCapability.capture(PhotoSpec())))
            assertEquals(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY,other.captureMode)
    }

    @Test fun emptyOrBrokenLensKeyFallsBackToBase() {
        val base = CameraSelector.DEFAULT_BACK_CAMERA
        assertSame(base, PhotoCapability.selector(base, ""))
        assertSame(base, PhotoCapability.selector(base, "X"))
    }
}
