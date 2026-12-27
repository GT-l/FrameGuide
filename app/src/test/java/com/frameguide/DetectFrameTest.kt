package com.frameguide

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class DetectFrameTest {
    private inline fun <reified T> stub(crossinline value: (String) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            value(method.name)
        } as T

    private fun proxy(bitmap: Bitmap, crop: Rect, rotation: Int = 0): ImageProxy = stub { method ->
        when (method) {
            "getCropRect" -> crop
            "toBitmap" -> bitmap
            "getImageInfo" -> stub<ImageInfo> {
                when (it) {
                    "getRotationDegrees" -> rotation
                    "getTimestamp" -> 1234L
                    else -> error(it)
                }
            }
            else -> error(method)
        }
    }

    @Test fun mediaPipeRecyclingInputDoesNotBreakBackgroundLockCallback() {
        val reader = PoseReader(RuntimeEnvironment.getApplication())
        val raw = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        var inputRecycledByModel = false
        var callbackBitmap: Bitmap? = null
        var deliveredJoints: List<Joint>? = null

        val joints = reader.detectFrame(
            proxy(raw, Rect(0, 0, 640, 480)), viewWidth = 300, viewHeight = 400, front = false, longEdge = 480,
            onImage = { image, found ->
                callbackBitmap = image
                deliveredJoints = found
                // 复刻「锁定无人背景」首帧： SceneTracker 会 copy 该位图。
                assertFalse(image.isRecycled)
                val alignment = SceneTracker(mirror = false).analyze(image, found)
                assertNotNull(alignment.ghost)
                assertNotNull(alignment.label)
            },
            readPose = { input ->
                assertTrue(input !== raw)
                input.recycle()
                inputRecycledByModel = true
                emptyList()
            }
        )

        assertTrue(inputRecycledByModel)
        assertEquals(0, joints.size)
        assertEquals(joints, deliveredJoints)
        assertEquals(480, callbackBitmap!!.width)
        assertEquals(360, callbackBitmap!!.height)
        // detectFrame 返回后按原约定回收 upright，不泄漏。
        assertTrue(callbackBitmap!!.isRecycled)
        assertTrue(raw.isRecycled)
    }

    @Test fun poseOnlyPassesTheUprightBitmapWithoutCopying() {
        val reader = PoseReader(RuntimeEnvironment.getApplication())
        val raw = Bitmap.createBitmap(320,240,Bitmap.Config.ARGB_8888)
        val source = raw.copy(Bitmap.Config.ARGB_8888,false)
        val result = reader.detectFrame(proxy(source,Rect(0,0,320,240)),320,240,false,640,
            readPose = { input ->
                assertSame(source,input)
                input.recycle()
                listOf(Joint(.5f,.25f))
            })
        assertTrue(source.isRecycled)
        assertEquals(listOf(Joint(.5f,.25f)),result)
        if (!raw.isRecycled) raw.recycle()
    }

    @Test fun readFailureStillRecyclesBitmapsAndPropagates() {
        val reader = PoseReader(RuntimeEnvironment.getApplication())
        val raw = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        var uprightInCallback: Bitmap? = null
        try {
            reader.detectFrame(
                proxy(raw, Rect(0, 0, 640, 480)), viewWidth = 300, viewHeight = 400, front = false, longEdge = 480,
                onImage = { image, _ -> uprightInCallback = image },
                readPose = { input -> throw IllegalStateException("model error on ${input.width}") }
            )
            fail("expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("model error"))
        }
        assertNull(uprightInCallback)
        assertTrue(raw.isRecycled)
    }

    @Test fun croppedBackgroundKeepsCallerBitmapAndUsesFrameShape() {
        val tracker = SceneTracker(true, FrameGeometry(2f,.8f))
        val frame = Bitmap.createBitmap(320,240,Bitmap.Config.ARGB_8888)
        try {
            val ghost = checkNotNull(tracker.analyze(frame,emptyList()).ghost)
            assertEquals(320,ghost.width)
            assertEquals(160,ghost.height)
            assertFalse(ghost.isRecycled)
            assertFalse(frame.isRecycled)
        } finally { tracker.close(); frame.recycle() }
    }

    @Test fun trackerRefusesLockWhenPersonInFrame() {
        val tracker = SceneTracker(mirror = false)
        val frame = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val result = tracker.analyze(frame, listOf(Joint(0.5f, 0.5f, 0.9f)))
        assertEquals("请让人物离开画面再锁定", result.label)
        assertNull(result.ghost)
        tracker.close()
    }
}
