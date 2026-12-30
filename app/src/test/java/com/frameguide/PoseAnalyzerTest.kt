package com.frameguide

import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

class PoseAnalyzerTest {
    private var closed = 0

    private inline fun <reified T> stub(crossinline value: (String) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            value(method.name)
        } as T

    private fun image(): ImageProxy = stub { method ->
        when (method) {
            "getImageInfo" -> stub<ImageInfo> { if (it == "getTimestamp") 1234L else error(it) }
            "close" -> { closed++; null }
            else -> error(method)
        }
    }

    @Test fun deliversTimestampAndClosesOnce() {
        val frames = mutableListOf<FrameResult>()
        val analyzer = PoseAnalyzer({ emptyList() }, { frames.add(it) }, { error("unexpected failure") }, { 42L })
        analyzer.analyze(image())
        assertEquals(listOf(FrameResult(1234, 42, emptyList())), frames)
        assertEquals(1, closed)
    }

    @Test fun throttledFrameIsClosedWithoutDecoding() {
        val analyzer = PoseAnalyzer({ error("unexpected inference") }, { error("unexpected frame") },
            { error("unexpected failure") }, { 10L }, { false })
        analyzer.analyze(image())
        assertEquals(1, closed)
    }

    @Test fun nativeRuntimeFailureNotifiesOnceAndClosesEveryFrame() {
        for (error in listOf(OutOfMemoryError(),UnsatisfiedLinkError())) {
            val before = closed
            var failed = 0
            val analyzer = PoseAnalyzer({ throw error },{ throw AssertionError() }, { failed++ }, { 12L })
            analyzer.analyze(image())
            analyzer.analyze(image())
            assertEquals(1,failed)
            assertEquals(before+2,closed)
        }
    }

    @Test fun closesFailedAndSkippedFramesWithoutRetryLoop() {
        var attempts = 0
        var failures = 0
        val analyzer = PoseAnalyzer(
            detect = { attempts++; error("model unavailable") },
            onFrame = { throw AssertionError("unexpected result") },
            onFailure = { failures++ },
            nowMs = { 42L }
        )
        analyzer.analyze(image())
        assertEquals(1, closed)
        analyzer.analyze(image())
        assertEquals(2, closed)
        assertEquals(1, attempts)
        assertEquals(1, failures)
    }
}
