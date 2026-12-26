package com.frameguide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameResultTest {
    private fun frame(timestamp: Long, started: Long = 100) =
        FrameResult(timestamp, started, emptyList())

    @Test fun ignoresDuplicateAndOutOfOrderFrames() {
        val gate = FrameGate()
        assertTrue(gate.accept(frame(1000), 101))
        assertFalse(gate.accept(frame(1000), 102))
        assertFalse(gate.accept(frame(999), 103))
        assertTrue(gate.accept(frame(1001), 104))
    }

    @Test fun expiresAtDeadlineEvenWhenDeliveryWasDelayed() {
        val gate = FrameGate()
        val deadline = 100 + FRAME_LIFETIME_MS
        assertTrue(gate.accept(frame(1), deadline - 1))
        assertFalse(gate.accept(frame(3), deadline))
        assertFalse(gate.accept(frame(2, deadline), deadline))
        assertTrue(gate.accept(frame(4, deadline), deadline))
    }

    @Test fun newSessionMayRestartCameraClock() {
        assertTrue(FrameGate().accept(frame(Long.MAX_VALUE), 100))
        assertTrue(FrameGate().accept(frame(0), 100))
    }

    @Test fun uprightAnalysisAndCaptureShareViewPort() {
        // 4:3 分析缓冲区和 16:9 照片在同一方形取景框内的对应位置。
        val analysis = PreviewTransform(640, 480, 1080, 1080, rotationDegrees = 90)
        val capture = PreviewTransform(1920, 1080, 1080, 1080, rotationDegrees = 90)
        val upright = PreviewTransform(480, 480, 1080, 1080)
        val result = upright.projectPose(listOf(Joint(.25f, .75f, .8f))).single()
        for (source in listOf(analysis, capture)) {
            val p = source.toView(NormPoint(.5f + .25f * source.imageHeight / source.imageWidth, .75f))
            assertEquals(p.x, result.x, 1e-5f)
            assertEquals(p.y, result.y, 1e-5f)
        }
        assertEquals(.8f, result.confidence, 0f)
    }

    @Test fun outsideJointsDoNotContributeToGuidance() {
        val transform = PreviewTransform(481, 640, 480, 640)
        val pose = transform.projectPose(listOf(Joint(0f, .2f), Joint(.5f, .5f), Joint(.5f, 1.2f)))
        assertEquals(listOf(0f, 1f, 0f), pose.map { it.confidence })
        assertEquals(.5f, pose[1].x, 1e-5f)
    }
}
