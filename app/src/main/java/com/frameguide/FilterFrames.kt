package com.frameguide

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow

/** 一次取景只缩放一次。小窗共享未套色的像素，慢消费者跳过中间帧。 */
internal class FilterFrames {
    val frame = MutableStateFlow<IntArray?>(null)
    @Volatile private var owner: Any? = null
    @Volatile private var nextMs = 0L

    @Synchronized fun connect(key: Any) {
        owner = key
        nextMs = 0
        frame.value = null
    }
    @Synchronized fun disconnect(key: Any) {
        if (owner === key) { owner = null; frame.value = null }
    }

    fun sample(key: Any, read: () -> IntArray) {
        if (key !== owner) return
        if (frame.subscriptionCount.value == 0) return
        val now = SystemClock.elapsedRealtime()
        if (now < nextMs) return
        nextMs = now + 150
        val pixels = try { read() } catch (_: Exception) { return } catch (_: OutOfMemoryError) { return }
        synchronized(this) {
            if (key === owner && frame.subscriptionCount.value > 0 && pixels.size == SIDE*SIDE) frame.value = pixels
        }
    }

    companion object {
        const val SIDE = 88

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

        fun tile(pixels: IntArray, lut: CubeLut?, strength: Float): Bitmap {
            val colors = if (lut == null) pixels else IntArray(pixels.size) { lut.color(pixels[it], strength) }
            return Bitmap.createBitmap(colors, SIDE, SIDE, Bitmap.Config.ARGB_8888)
        }
    }
}
