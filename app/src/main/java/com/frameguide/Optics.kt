package com.frameguide

import kotlinx.serialization.Serializable
import kotlin.math.*

@Serializable
internal data class Gear(
    val name: String = "哈苏 X2D · 55 mm", val width: Double = 43.8, val height: Double = 32.9,
    val focal: Double = 55.0, val fastest: Double = 2.5, val crop: Double = 1.0,
    val portrait: Boolean = true, val aperture: Double = 4.0, val coc: Double = .04,
    val distance: Double? = null, val ev: Double? = null, val moving: Boolean = false
) {
    init {
        require(name.isNotBlank() && width in 1.0..300.0 && height in 1.0..300.0)
        require(focal in 1.0..3000.0 && fastest in .5..64.0 && aperture in fastest..128.0)
        require(crop in 1.0..10.0 && coc in .001..1.0)
        require(distance == null || (distance in .01..100000.0 && distance*1000 > focal))
        require(ev == null || ev in -10.0..25.0)
    }

    val horizontal get() = fov((if (portrait) height else width)/crop, focal)
    val vertical get() = fov((if (portrait) width else height)/crop, focal)

    fun frame(phoneHorizontal: Double, aspect: Double, widthScale: Double = 1.0): LensFrame {
        require(phoneHorizontal in 1.0..175.0 && aspect > 0 && widthScale.isFinite() && widthScale > 0)
        val half = tan(Math.toRadians(phoneHorizontal)/2) * widthScale
        return LensFrame(tan(Math.toRadians(horizontal)/2)/half,
            tan(Math.toRadians(vertical)/2)*aspect/half)
    }

    fun depth(): Depth {
        val h = focal*focal/(aperture*coc) + focal
        val u = distance?.times(1000) ?: return Depth(h/1000, null, null)
        val near = (h-focal)*u/(h+u-2*focal)
        val far = if (u >= h) null else (h-focal)*u/(h-u)
        return Depth(h/1000, near/1000, far?.div(1000))
    }

    fun exposure(): String {
        val light = ev ?: return "缺少测光 EV100"
        val denominator = max(if (moving) 500 else 125, ceil(focal).toInt())
        val iso = 100 * aperture * aperture * denominator / 2.0.pow(light)
        return when {
            iso < 100 -> "ISO 100 · 约 1/${(denominator*100/iso).roundToLong()} 秒"
            iso > 102400 -> "光线不足，请补光或增大光圈"
            else -> "约 1/$denominator 秒 · ISO ${iso.roundToInt()}"
        }
    }
}

internal fun fov(span: Double, distance: Double) = Math.toDegrees(2*atan(span/(2*distance)))
internal data class LensFrame(val width: Double, val height: Double) {
    val covered get() = width <= 1.00001 && height <= 1.00001
}
internal data class Depth(val hyperfocal: Double, val near: Double?, val far: Double?)


internal enum class SensorFormat(val label: String, val width: Double, val height: Double) {
    MICRO("M4/3",17.3,13.0), APS_C("APS-C",23.5,15.6), FULL("全画幅",36.0,24.0),
    DIGITAL("4433",44.0,33.0), SIX_FOUR_FIVE("645",56.0,41.5),
    SQUARE("6×6",56.0,56.0), SIX_SEVEN("6×7",70.0,56.0), XPAN("XPan",65.0,24.0)
}
