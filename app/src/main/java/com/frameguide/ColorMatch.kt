package com.frameguide

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** 仅保留整幅画面的色彩统计，像素顺序和 EXIF 均不进入色彩库。 */
internal class ColorProfile private constructor(
    private val tone: FloatArray,
    private val red: Float,
    private val blue: Float,
    private val saturation: Float
) {
    companion object {
        fun read(resolver: ContentResolver, uri: Uri): ColorProfile {
            val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver,uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                val edge = max(info.size.width,info.size.height)
                decoder.setTargetSampleSize(1 + (edge-1)/384)
            }
            return try { sample(image) } finally { image.recycle() }
        }

        fun sample(image: Bitmap, frame: FrameGeometry = FrameGeometry(), front: Boolean = false): ColorProfile {
            val area = frame.rawBox(image.width,image.height,if (front) 2 else 1)
            val line = IntArray(area.width)
            val step = 1 + (max(area.width,area.height)-1)/192
            val stats = Stats()
            for (y in area.y until area.y+area.height step step) {
                image.getPixels(line,0,area.width,area.x,y,area.width,1)
                for (x in line.indices step step) stats.add(line[x])
            }
            return stats.finish()
        }
    }

    internal class Stats {
        private val histogram = IntArray(256)
        private var count = 0
        private var red = 0.0
        private var blue = 0.0
        private var saturation = 0.0
        fun add(pixel: Int) {
            if (pixel ushr 24 < 224) return
            val r = pixel ushr 16 and 255
            val g = pixel ushr 8 and 255
            val b = pixel and 255
            val y = (.2126*r + .7152*g + .0722*b)
            histogram[y.roundToInt()]++
            count++
            red += r-y
            blue += b-y
            saturation += maxOf(r,g,b)-minOf(r,g,b)
        }
        fun finish(): ColorProfile {
            require(count >= 64) { "可用像素过少，请换一张照片" }
            fun quantile(percent: Int): Float {
                var sum = 0
                for (i in histogram.indices) {
                    sum += histogram[i]
                    if (sum*100 >= count*percent) return i/255f
                }
                return 1f
            }
            val tone = floatArrayOf(quantile(10),quantile(50),quantile(90))
            require(tone.last()-tone.first() >= .05f) { "明暗变化太少，请换一张照片或调整取景" }
            val scale = 1.0 / (255 * count)
            return ColorProfile(tone,(red*scale).toFloat(),(blue*scale).toFloat(),(saturation*scale).toFloat())
        }
    }

    /** 用受限的亮度曲线、平均色偏和饱和度拟合 SDR 色表，避免把场景内容差异当成强烈滤镜。 */
    fun match(target: ColorProfile): CubeLut {
        val chroma = when {
            target.saturation < .012f && saturation >= .012f -> 0f
            else -> ((target.saturation+.05f)/(saturation+.05f)).coerceIn(.6f,1.4f)
        }
        val dr = (target.red-red*chroma).coerceIn(-.12f,.12f)
        val db = (target.blue-blue*chroma).coerceIn(-.12f,.12f)
        val dg = -(.2126f*dr + .0722f*db)/.7152f
        // 在相邻分位点重合时，使用有最小间隔的锚点。两端保留纯黑、纯白。
        val anchors = floatArrayOf(0f, tone[0].coerceIn(.04f,.88f), 0f, tone[2].coerceIn(.12f,.96f), 1f)
        anchors[2] = tone[1].coerceIn(anchors[1]+.039f,anchors[3]-.039f)
        val shift = FloatArray(5)
        for (i in 1..3) shift[i] = (target.tone[i-1]-tone[i-1]).coerceIn(-.18f,.18f)
        // 限制亮度斜率，保证灰阶次序，避免局部反转或过度拉伸。
        for (i in 1..3) {
            val step = anchors[i]-anchors[i-1]
            shift[i] = shift[i].coerceIn(shift[i-1]-.7f*step,shift[i-1]+step)
        }
        for (i in 3 downTo 1) {
            val step = anchors[i+1]-anchors[i]
            shift[i] = shift[i].coerceIn(shift[i+1]-step,shift[i+1]+.7f*step)
        }
        return CubeLut.generate { r,g,b ->
            val y = .2126f*r+.7152f*g+.0722f*b
            var i = 1
            while (i < 4 && y > anchors[i]) i++
            val t = (y-anchors[i-1])/(anchors[i]-anchors[i-1])
            val brightness = y + shift[i-1]*(1-t) + shift[i]*t
            val weight = ((1f-abs(2*y-1))*2f).coerceIn(0f,1f)
            fun map(input: Float, offset: Float) =
                (brightness + (input-y)*chroma + offset*weight).coerceIn(0f,1f)
            floatArrayOf(map(r,dr),map(g,dg),map(b,db))
        }
    }
}
