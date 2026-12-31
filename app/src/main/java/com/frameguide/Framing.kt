package com.frameguide

import androidx.compose.ui.unit.IntSize
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.*

internal enum class PhotoRatio(val label: String, private val landscape: Float? = null) {
    STANDARD("4:3", 4f/3), WIDE("16:9", 16f/9), FILL("铺满"),
    SQUARE("1:1", 1f), FULL("3:2", 1.5f), LARGE("5:4", 1.25f),
    SOCIAL("4:5", 1.25f), MEDIUM("6:7", 7f/6), PANORAMA("2:1", 2f),
    CINEMA("2.35:1", 2.35f), ULTRA("2.76:1", 2.76f), XPAN("65:24", 65f/24),
    CUSTOM("自定义");

    fun aspect(horizontal: Boolean): Float? = landscape?.let { if (horizontal) it else 1f / it }
}

internal enum class FrameDirection(val label: String) {
    AUTO("随设备"), HORIZONTAL("横幅"), VERTICAL("竖幅")
}
internal enum class FrameMask(val label: String, val opacity: Float) {
    BLACK("黑边", 1f), DIM("半透明", .58f), LINE("边框", 0f)
}
internal enum class PhotoOutput(val label: String) {
    CROP("仅成片"), ORIGINAL("仅原图"), BOTH("原图和成片")
}

@Serializable
internal data class FrameSettings(
    val ratio: PhotoRatio = PhotoRatio.STANDARD,
    val direction: FrameDirection = FrameDirection.AUTO,
    val width: Float = 3f, val height: Float = 2f,
    val offset: Float = .5f,
    val mask: FrameMask = FrameMask.BLACK,
    val output: PhotoOutput = PhotoOutput.CROP
) {
    init {
        require(offset in 0f..1f && validDimensions(width, height))
    }

    fun select(option: PhotoRatio) = copy(ratio = option, offset = .5f, direction = when (option) {
        PhotoRatio.SOCIAL, PhotoRatio.MEDIUM -> FrameDirection.VERTICAL
        PhotoRatio.LARGE -> FrameDirection.HORIZONTAL
        PhotoRatio.CUSTOM -> if (width >= height) FrameDirection.HORIZONTAL else FrameDirection.VERTICAL
        else -> FrameDirection.AUTO
    })

    fun geometry(horizontal: Boolean): FrameGeometry {
        val wide = when (direction) {
            FrameDirection.AUTO -> horizontal
            FrameDirection.HORIZONTAL -> true
            FrameDirection.VERTICAL -> false
        }
        val aspect = if (ratio == PhotoRatio.CUSTOM) {
            val long = max(width, height)
            val short = min(width, height)
            if (wide) long / short else short / long
        } else ratio.aspect(wide)
        return FrameGeometry(aspect, offset)
    }

    companion object {
        fun validDimensions(w: Float, h: Float) = w in .01f..10000f && h in .01f..10000f && w/h in .25f..4f

        fun restore(json: String?, legacy: String?): FrameSettings {
            if (json != null) runCatching { Json.decodeFromString<FrameSettings>(json) }.getOrNull()?.let { return it }
            return FrameSettings(ratio = PhotoRatio.entries.find { it.name == legacy } ?: PhotoRatio.STANDARD)
        }
    }
}

/** 成片框坐标以已转正、按预览镜像后的画面为准，右边和底边不包含在范围内。 */
internal data class CropBox(val x: Int, val y: Int, val width: Int, val height: Int) {
    val size get() = IntSize(width, height)
    fun project(p: Joint, outer: IntSize): Joint {
        val u = (p.x * outer.width - x) / width
        val v = (p.y * outer.height - y) / height
        return Joint(u, v, if (u in 0f..1f && v in 0f..1f) p.confidence else 0f)
    }
}

internal data class FrameGeometry(val aspect: Float? = null, val offset: Float = .5f) {
    init {
        require((aspect == null || aspect in .25f..4f) && offset in 0f..1f)
    }
    fun box(w: Int, h: Int): CropBox {
        require(w > 0 && h > 0)
        val r = aspect ?: return CropBox(0, 0, w, h)
        val width = (h*r).roundToInt().coerceIn(1, w)
        val height = (w/r).roundToInt().coerceIn(1, h)
        return CropBox(((w-width)*offset).roundToInt(), ((h-height)*offset).roundToInt(), width, height)
    }

    // 还原到 JPEG 编码坐标，保留原 EXIF 标签。前置分析图可用方向 2 表示水平翻转。
    fun rawBox(w: Int, h: Int, orientation: Int): CropBox {
        require(orientation in 1..8)
        val swap = orientation >= 5
        val b = if (swap) box(h, w) else box(w, h)
        val width = if (swap) b.height else b.width
        val height = if (swap) b.width else b.height
        val x = if (swap) b.y else b.x
        val y = if (swap) b.x else b.y
        return CropBox(
            if (orientation in listOf(2,3,7,8)) w-x-width else x,
            if (orientation in listOf(3,4,6,7)) h-y-height else y,
            width, height
        )
    }
}

internal data class Shot(val geometry: FrameGeometry, val output: PhotoOutput, val grade: Grade? = null, val depth: SimulatedDepth? = null)
