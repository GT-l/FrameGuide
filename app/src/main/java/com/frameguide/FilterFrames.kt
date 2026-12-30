package com.frameguide

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

/** 缩略图始终保持清晰；按生产和消费者的实际耗时调整刷新间隔，不排队补画旧帧。 */
internal class FilterPacing {
    private var producerMs = 0.0
    private var consumerMs = 0.0

    fun reset() {
        producerMs = 0.0
        consumerMs = 0.0
    }

    fun producer(ms: Long) { producerMs = smooth(producerMs, ms) }
    fun consumer(ms: Long) { consumerMs = smooth(consumerMs, ms) }

    fun interval(subscribers: Int): Long = maxOf(
        67L, (producerMs * 4).roundToLong(),
        (consumerMs * subscribers.coerceAtLeast(1) * .75).roundToLong()
    ).coerceAtMost(250L)

    private fun smooth(old: Double, ms: Long): Double =
        if (old == 0.0) ms.coerceAtLeast(1).toDouble()
        else old * .75 + ms.coerceAtLeast(1) * .25
}

/** 小窗共享一份未套色像素，StateFlow 合并中间帧，慢消费者只取最新画面。 */
internal class FilterFrames(private val nowMs: () -> Long = SystemClock::elapsedRealtime) {
    val frame = MutableStateFlow<IntArray?>(null)
    private var owner: Any? = null
    @Volatile var generation = 0L
        private set
    private var nextMs = 0L
    private val pacing = FilterPacing()

    @Synchronized fun connect(key: Any) {
        owner = key
        generation++
        nextMs = 0
        pacing.reset()
        frame.value = null
    }

    @Synchronized fun disconnect(key: Any) {
        if (owner === key) {
            owner = null
            generation++
            frame.value = null
        }
    }

    /** 用实际绘制耗时控制生产频率；只接受当前会话的测量。 */
    @Synchronized fun recordWork(token: Long, elapsedMs: Long) {
        if (generation == token && owner != null) pacing.consumer(elapsedMs)
    }

    fun sample(key: Any, read: () -> IntArray?) {
        val now = nowMs()
        val token = synchronized(this) {
            if (key !== owner || frame.subscriptionCount.value == 0 || now < nextMs) return
            nextMs = now + pacing.interval(frame.subscriptionCount.value)
            generation
        }
        val pixels = try { read() } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
        synchronized(this) {
            if (key !== owner || generation != token) return
            pacing.producer((nowMs()-now).coerceAtLeast(0L))
            nextMs = maxOf(nextMs, now + pacing.interval(frame.subscriptionCount.value))
            if (frame.subscriptionCount.value > 0 && pixels?.size == SIDE*SIDE) frame.value = pixels
        }
    }

    companion object {
        /** 192 像素约等于 64dp 在 3× 屏幕上的实际尺寸，避免 88px 小窗被显著放大。 */
        const val SIDE = 192

        fun center(image: Bitmap, mirror: Boolean, rotation: Int = 0, flipY: Boolean = false): IntArray {
            val side = minOf(image.width, image.height)
            val x = (image.width-side)/2
            val y = (image.height-side)/2
            val tile = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(tile)
                canvas.translate(SIDE/2f, SIDE/2f)
                if (mirror) canvas.scale(-1f, 1f)
                canvas.rotate(rotation.toFloat())
                if (flipY) canvas.scale(1f, -1f)
                canvas.translate(-SIDE/2f, -SIDE/2f)
                canvas.drawBitmap(image, Rect(x,y,x+side,y+side), Rect(0,0,SIDE,SIDE), Paint(Paint.FILTER_BITMAP_FLAG))
                return IntArray(SIDE*SIDE).also { tile.getPixels(it, 0, SIDE, 0, 0, SIDE, SIDE) }
            } finally { tile.recycle() }
        }

        /** GL_RGBA 首行在图像底部。直接转到 ARGB 和最终方向，不创建两张中间 Bitmap。 */
        fun fromRgba(buffer: ByteBuffer, mirror: Boolean, rotation: Int): IntArray {
            val src = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).apply { rewind() }.asIntBuffer()
            val pixels = IntArray(SIDE*SIDE)
            val last = SIDE - 1
            val angle = ((rotation % 360) + 360) % 360
            for (y in 0 until SIDE) {
                val uprightY = last - y
                for (x in 0 until SIDE) {
                    var targetX: Int
                    val targetY: Int
                    when (angle) {
                        90 -> { targetX = last - uprightY; targetY = x }
                        180 -> { targetX = last - x; targetY = last - uprightY }
                        270 -> { targetX = uprightY; targetY = last - x }
                        else -> { targetX = x; targetY = uprightY }
                    }
                    if (mirror) targetX = last - targetX
                    val rgba = src.get()
                    pixels[targetY*SIDE + targetX] = (rgba and 0xff00ff00.toInt()) or
                        ((rgba and 255) shl 16) or ((rgba ushr 16) and 255)
                }
            }
            return pixels
        }

        fun tile(pixels: IntArray, lut: CubeLut?, strength: Float): Bitmap =
            ThumbnailColorizer(lut).tile(pixels, strength)
    }
}

/** 每个可见小窗只缓存最近的精确 RGB 插值；不量化颜色，不使用低精度近似 LUT。 */
internal class ThumbnailColorizer(private val lut: CubeLut?) {
    // 64K 个直接映射槽，RGB+1 作 key（0 表示空）；每窗固定 512 KiB。
    private var keys: IntArray? = null
    private var colors: IntArray? = null
    private var scratch: IntArray? = null
    private var previousTone = neutralTone
    private var previousStrength = -1f

    fun tile(pixels: IntArray, strength: Float, tone: Develop = neutralTone): Bitmap {
        val cube = lut
        if (cube == null || (strength == 0f && tone == neutralTone)) {
            return Bitmap.createBitmap(pixels, FilterFrames.SIDE, FilterFrames.SIDE, Bitmap.Config.ARGB_8888)
        }
        val keyTable = keys ?: IntArray(1 shl 16).also { keys = it }
        val colorTable = colors ?: IntArray(keyTable.size).also { colors = it }
        if (previousStrength != strength || tone != previousTone) {
            previousTone = tone
            keyTable.fill(0)
            previousStrength = strength
        }
        // 实例只由一个小窗串行消费。createBitmap 会复制像素，只复用 CPU 临时数组，
        // 已交给 Compose 的不可变位图仍由 Android 管理，不能和渲染线程抢占同一块内存。
        val mapped = scratch?.takeIf { it.size == pixels.size } ?: IntArray(pixels.size).also { scratch = it }
        for (i in pixels.indices) {
            val pixel = pixels[i]
            val key = (pixel and 0xffffff) + 1
            val index = (key * -1640531527) ushr 16
            if (keyTable[index] != key) {
                val base = cube.color(pixel, strength)
                val color = (if (tone == neutralTone) base else tone.color(base)) and 0xffffff
                keyTable[index] = key
                colorTable[index] = color
            }
            mapped[i] = (pixel and 0xff000000.toInt()) or colorTable[index]
        }
        return Bitmap.createBitmap(mapped, FilterFrames.SIDE, FilterFrames.SIDE, Bitmap.Config.ARGB_8888)
    }
}
