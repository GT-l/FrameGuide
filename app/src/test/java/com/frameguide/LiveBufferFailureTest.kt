package com.frameguide

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.camera.video.Recorder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileFilter
import java.lang.reflect.Field
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** P1-7/P1-8 定向回归：OOM/LinkageError 等 Throwable 必须结算、释放资源且不终止调用方。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class LiveBufferFailureTest {
    // 用反射访问 jdk.unsupported 的 Unsafe，避免 Kotlin 编译期依赖 internal sun.misc 包。
    private val unsafe: Any by lazy {
        Class.forName("sun.misc.Unsafe")
            .getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)!!
    }

    private fun allocate(type: Class<*>): Any =
        unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, type)

    private fun staticOffset(field: Field): Long =
        unsafe.javaClass.getMethod("staticFieldOffset", Field::class.java).invoke(unsafe, field) as Long

    private fun getObjectStatic(field: Field): Any? =
        unsafe.javaClass.getMethod("getObject", Any::class.java, Long::class.javaPrimitiveType)
            .invoke(unsafe, field.declaringClass, staticOffset(field))

    private fun putObjectStatic(field: Field, value: Any?) {
        unsafe.javaClass.getMethod("putObject", Any::class.java, Long::class.javaPrimitiveType, Any::class.java)
            .invoke(unsafe, field.declaringClass, staticOffset(field), value)
    }

    private fun jpeg(): ByteArray {
        val image = Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        image.compress(Bitmap.CompressFormat.JPEG, 90, out)
        image.recycle()
        return out.toByteArray()
    }

    private fun box(type: String, payload: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out ->
            DataOutputStream(out).use { data ->
                data.writeInt(8 + payload.size)
                data.writeBytes(type)
                data.write(payload)
            }
        }.toByteArray()

    private fun clip(): ByteArray = box("ftyp", "isom".toByteArray() + ByteArray(4)) +
        box("moov", ByteArray(4)) + box("mdat", ByteArray(8))

    private fun buffer(context: Context = RuntimeEnvironment.getApplication()): LiveBuffer =
        LiveBuffer(context, allocate(Recorder::class.java) as Recorder) {}

    /** 直接驱动 MotionPair 到 MOTION 分支，复用 LiveBuffer 的真实结算路径。 */
    private fun triggerMotion(buffer: LiveBuffer, still: File, clip: File,
                              publish: (LiveMedia?) -> Unit, fail: () -> Unit) {
        val segment = buffer.Segment(clip)
        // Simulate Start and a positive Status before the shutter can claim a segment.
        segment.javaClass.getDeclaredField("started").apply { isAccessible = true }.setBoolean(segment, true)
        segment.javaClass.getDeclaredField("mediaUs").apply { isAccessible = true }.setLong(segment, 40000L)
        segment.javaClass.getDeclaredField("sampleMs").apply { isAccessible = true }
            .setLong(segment, android.os.SystemClock.elapsedRealtime())
        assertTrue(segment.claim(still, publish, fail))
        segment.photo(true)
        LiveBuffer.Segment::class.java
            .getDeclaredMethod("finish", Boolean::class.javaPrimitiveType, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(segment, true, 100_000L)
    }

    /** getPath() 在第 N 次调用时抛 OOM：RandomAccessFile / FileInputStream / File.createTempFile 均经此路径。 */
    private class OomPathFile(path: String) : File(path) {
        @Volatile var armed = false
        @Volatile var throwOnCall = 0
        private var calls = 0
        override fun getPath(): String {
            if (armed && ++calls >= throwOnCall) throw OutOfMemoryError("injected OOM")
            return super.getPath()
        }
    }

    private fun replaceIoDispatcher(dispatcher: CoroutineDispatcher): CoroutineDispatcher {
        // getDeclaredField 不触发 <clinit>，先确保 Dispatchers 已初始化再读静态字段。
        Class.forName(Dispatchers::class.java.name, true, Dispatchers::class.java.classLoader)
        val field = Dispatchers::class.java.getDeclaredField("IO")
        val old = getObjectStatic(field) as CoroutineDispatcher
        putObjectStatic(field, dispatcher)
        return old
    }

    private fun restoreIoDispatcher(old: CoroutineDispatcher) {
        putObjectStatic(Dispatchers::class.java.getDeclaredField("IO"), old)
    }

    private fun rolling(queue: MutableList<LiveBuffer.Segment>, status: (String) -> Unit = {}): LiveBuffer {
        return LiveBuffer(RuntimeEnvironment.getApplication(),allocate(Recorder::class.java) as Recorder,
            launchSegment = { segment ->
                segment.clip.writeBytes(clip())
                segment.javaClass.getDeclaredField("started").apply { isAccessible = true }.setBoolean(segment,true)
                queue.add(segment)
            },status = status).also { it.setRunning(true) }
    }

    @Test fun shutterBeforeProgressDuringStopAndAfterFinalizeCanAllSaveExactlyOnce() {
        for (phase in 0..2) {
            val queue = mutableListOf<LiveBuffer.Segment>()
            val status = mutableListOf<String>()
            val buffer = rolling(queue) { status.add(it) }
            val segment = queue.single()
            assertFalse(status.any { it.startsWith("实况已就绪") })
            if (phase > 0) {
                segment.progress(900000,true)
                assertEquals("实况已就绪 · 有声",status.last())
                segment.progress(910000,false)
                assertEquals("实况已就绪 · 静音",status.last())
                assertTrue(segment.readyForShot())
                segment.stop()
            }
            if (phase == 2) segment.finish(true,1000000)
            val still = File.createTempFile("still-", ".jpg", segment.clip.parentFile).apply { writeBytes(jpeg()) }
            val delivered = CountDownLatch(1)
            val count = AtomicInteger()
            var result: LiveMedia? = null
            val owner = buffer.claim(still, { result = it; count.incrementAndGet(); delivered.countDown() },
                { fail("unexpected failure") },GoogleMotion)
            assertSame(segment,owner)
            if (phase == 0) segment.progress(100000)
            segment.photo(true)
            segment.finish(true,1000000)
            segment.finish(false,0)
            assertTrue(delivered.await(5,TimeUnit.SECONDS))
            assertEquals(1,count.get())
            assertNotNull(result?.motion)
            assertTrue(MotionPhoto.videoOffset(result!!.motion!!) > 0)
            result!!.delete()
            still.delete()
            val next = queue.last()
            assertNotSame(segment,next)
            next.progress(300000)
            assertTrue(next.readyForShot())
            buffer.setRunning(false)
            next.finish(true,400000)
            assertFalse(next.clip.exists())
        }
    }

    @Test fun automaticLimitBridgesOnlyRecentFramesAndWatchdogDoesNotRefreshStaleOnes() {
        val queue = mutableListOf<LiveBuffer.Segment>()
        val buffer = rolling(queue)
        val first = queue.single()
        first.progress(500_000)
        first.finish(true,550_000)
        assertTrue(first.clip.exists())
        val stalled = queue.last()
        stalled.progress(300_000)
        assertFalse(first.clip.exists())
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(800,TimeUnit.MILLISECONDS)
        assertFalse(stalled.freshEnd())
        stalled.finish(true,300_000)
        assertFalse(stalled.clip.exists())
        buffer.setRunning(false)
        queue.last().finish(false,0)
    }

    @Test fun failedSegmentRetriesOnceAndBackgroundDropsUnclaimedHistory() {
        val queue = mutableListOf<LiveBuffer.Segment>()
        val buffer = rolling(queue)
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        queue.single().finish(false,0)
        looper.idleFor(550,TimeUnit.MILLISECONDS)
        assertEquals(2,queue.size)
        val good = queue.last()
        good.progress(500000)
        good.stop()
        good.finish(true,0)
        assertTrue(good.clip.exists())
        buffer.setRunning(false)
        assertFalse(good.clip.exists())
        queue.last().finish(true,800000)
        assertEquals(3,queue.size)
    }

    @Test fun oomDuringTempFileCreationSettlesOnceAndResetsSaving() {
        val dir = RuntimeEnvironment.getApplication().cacheDir
        val oomDir = OomPathFile(dir.absolutePath).apply { armed = true; throwOnCall = 1 }
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getCacheDir(): File = oomDir
        }
        val still = File.createTempFile("still-", ".jpg", dir).apply { writeBytes(jpeg()) }
        val clip = File.createTempFile("clip-", ".mp4", dir).apply { writeBytes(clip()) }
        val done = CountDownLatch(1)
        val published = AtomicInteger()
        val failed = AtomicInteger()
        var media: LiveMedia? = null
        var saving = true // 对应 CameraSession.kt:293 的 saving 语义
        try {
            triggerMotion(buffer(context), still, clip, publish = {
                published.incrementAndGet()
                synchronized(this) { media = it }
                saving = false
                done.countDown()
            }, fail = {
                failed.incrementAndGet()
                saving = false
                done.countDown()
            })
            assertTrue("publish/fail 未回调", done.await(5, TimeUnit.SECONDS))
            assertEquals(1, published.get() + failed.get())
            assertEquals(1, published.get())
            assertEquals(0, failed.get())
            assertFalse("saving 未复位", saving)
            assertNotNull(media)
            assertNull(media!!.motion)
            assertTrue(media!!.video.exists())
            assertEquals(0, dir.listFiles(FileFilter { it.name.startsWith("motion-") })!!.size)
        } finally {
            still.delete()
            clip.delete()
            media?.delete()
        }
    }

    @Test fun oomDuringMotionPhotoBuildDeletesTempFileAndSettlesOnce() {
        val dir = RuntimeEnvironment.getApplication().cacheDir
        val still = OomPathFile(File.createTempFile("still-", ".jpg", dir).absolutePath).apply { writeBytes(jpeg()) }
        val clip = File.createTempFile("clip-", ".mp4", dir).apply { writeBytes(clip()) }
        val probe = File.createTempFile("probe-", ".jpg", dir)
        still.armed = true
        still.throwOnCall = 3 // 1: jpegLayout, 2: endsAtFirstEoi, 3: build 内的 still.inputStream()
        try {
            // 先确认 OOM 确实从 MotionPhoto.build 逃逸（build 只 catch Exception）。
            assertThrows(OutOfMemoryError::class.java) { MotionPhoto.build(still, clip, probe) }
        } finally {
            probe.delete()
            still.armed = false
        }
        val done = CountDownLatch(1)
        val published = AtomicInteger()
        val failed = AtomicInteger()
        var media: LiveMedia? = null
        var saving = true
        still.armed = true
        still.throwOnCall = 3
        try {
            triggerMotion(buffer(), still, clip, publish = {
                published.incrementAndGet()
                synchronized(this) { media = it }
                saving = false
                done.countDown()
            }, fail = {
                failed.incrementAndGet()
                saving = false
                done.countDown()
            })
            assertTrue("publish/fail 未回调", done.await(5, TimeUnit.SECONDS))
            assertEquals(1, published.get() + failed.get())
            assertEquals(1, published.get())
            assertEquals(0, failed.get())
            assertFalse("saving 未复位", saving)
            assertNotNull(media)
            assertNull(media!!.motion)
            assertTrue(media!!.video.exists())
            // finally 必须删除 build 已创建的 motion- 临时文件。
            assertEquals(0, dir.listFiles(FileFilter { it.name.startsWith("motion-") })!!.size)
        } finally {
            still.armed = false
            still.delete()
            clip.delete()
            media?.delete()
        }
    }

    @Test fun ioDispatchRejectionPreservesCompletedJpeg() {
        val rejected = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) =
                throw RejectedExecutionException("IO rejected")
        }
        val dir = RuntimeEnvironment.getApplication().cacheDir
        val still = File.createTempFile("still-", ".jpg", dir).apply { writeBytes(jpeg()) }
        val clip = File.createTempFile("clip-", ".mp4", dir).apply { writeBytes(clip()) }
        val failed = CountDownLatch(1)
        val published = AtomicInteger()
        val old = replaceIoDispatcher(rejected)
        try {
            triggerMotion(buffer(), still, clip,
                publish = { assertNull(it); published.incrementAndGet() },
                fail = { failed.countDown() })
            assertEquals(1, published.get())
            assertEquals(1L, failed.count)
            assertTrue(still.isFile)
            assertFalse(clip.exists())
        } finally {
            restoreIoDispatcher(old)
            still.delete()
            clip.delete()
        }
    }

    private val streamField = PoseReader::class.java.getDeclaredField("stream").apply { isAccessible = true }
    private val streamGpuField = PoseReader::class.java.getDeclaredField("streamGpu").apply { isAccessible = true }
    private val closedField = PoseReader::class.java.getDeclaredField("closed").apply { isAccessible = true }

    @Test fun gpuInitThrowableFallsBackToCpuAndReportsControllableFailure() {
        // JVM 单测无 MediaPipe 原生库，PoseLandmarker 静态初始化抛 LinkageError（与 UnsatisfiedLinkError 同类）。
        val reader = PoseReader(RuntimeEnvironment.getApplication())
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        try {
            val thrown = assertThrows(IllegalStateException::class.java) { reader.readFrame(bitmap, 1L) }
            assertTrue("LinkageError 应被包装为可控 IllegalStateException", thrown.cause is LinkageError)
            assertNull(streamField.get(reader))
            assertFalse(streamGpuField.get(reader) as Boolean)
            assertFalse("CPU 也失败时不应误报已回退 CPU", reader.consumeGpuFallback())
        } finally {
            reader.close()
            bitmap.recycle()
        }
    }

    @Test fun gpuRuntimeThrowableClosesGpuAndCpuFallbackFailureIsControllable() {
        val reader = PoseReader(RuntimeEnvironment.getApplication())
        streamGpuField.setBoolean(reader, true)
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        try {
            val thrown = assertThrows(IllegalStateException::class.java) { reader.readFrame(bitmap, 1L) }
            assertTrue("CPU 兜底失败应包装为可控 IllegalStateException", thrown.cause is LinkageError)
            assertNull(streamField.get(reader))
            assertFalse(streamGpuField.get(reader) as Boolean)
            assertTrue("已回退 CPU 应置位提示", reader.consumeGpuFallback())
            assertFalse(reader.consumeGpuFallback())
            // 直接验证 OOM/UnsatisfiedLinkError 到可控异常的转换规则。
            val controllable = PoseReader::class.java.getDeclaredMethod("controllable", Throwable::class.java)
                .apply { isAccessible = true }
            val oom = OutOfMemoryError("injected OOM")
            val wrapped = controllable.invoke(reader, oom) as Throwable
            assertTrue(wrapped is IllegalStateException && wrapped.cause === oom)
            val link = UnsatisfiedLinkError("no jni")
            val wrappedLink = controllable.invoke(reader, link) as Throwable
            assertTrue(wrappedLink is IllegalStateException && wrappedLink.cause === link)
        } finally {
            reader.close()
            bitmap.recycle()
        }
    }

    @Test fun closeIsIdempotentAndPreventsRecreation() {
        val reader = PoseReader(RuntimeEnvironment.getApplication())
        reader.close()
        reader.close()
        assertTrue(closedField.get(reader) as Boolean)
        assertNull(streamField.get(reader))
        assertFalse(streamGpuField.get(reader) as Boolean)
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        try {
            assertTrue(assertThrows(IllegalStateException::class.java) { reader.read(bitmap) }
                .message!!.contains("已关闭"))
            assertTrue(assertThrows(IllegalStateException::class.java) { reader.readFrame(bitmap, 1L) }
                .message!!.contains("已关闭"))
        } finally {
            bitmap.recycle()
        }
    }
}
