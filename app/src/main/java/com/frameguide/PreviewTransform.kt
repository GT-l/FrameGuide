package com.frameguide

import kotlin.math.max
import kotlin.math.min

/** 归一化坐标点：0..1，左上角为原点。图像与预览共用同一结构。 */
data class NormPoint(val x: Float, val y: Float)

/** 图像放进预览区域的策略。 */
enum class FitMode {
    /** 等比放大到完全覆盖预览并居中裁切（相机预览用）。 */
    FILL,

    /** 等比缩小到完整可见并居中留边（参考图 / 模板叠加用）。 */
    FIT
}

/**
 * 归一化图像坐标 → 归一化预览坐标的纯几何映射（FG-101）。
 *
 * 坐标约定：输入坐标以**未旋转图像**的左上角为原点；输出坐标以预览 View 左上角为原点。
 * 处理顺序固定为：旋转（顺时针 [rotationDegrees]）→ 居中缩放/裁切（[mode]）→ 水平镜像 → 归一化。
 * [toImage] 是 [toView] 的严格逆运算，用于把预览上的触摸位置还原回图像坐标。
 */
class PreviewTransform(
    val imageWidth: Int,
    val imageHeight: Int,
    val viewWidth: Int,
    val viewHeight: Int,
    rotationDegrees: Int = 0,
    val mirror: Boolean = false,
    val mode: FitMode = FitMode.FILL
) {
    init {
        require(imageWidth > 0 && imageHeight > 0) { "图像尺寸必须为正: ${imageWidth}x${imageHeight}" }
        require(viewWidth > 0 && viewHeight > 0) { "预览尺寸必须为正: ${viewWidth}x${viewHeight}" }
    }

    /** 归一化到 0 / 90 / 180 / 270（非 90 的倍数就近取整到最近方向）。 */
    val rotation: Int = ((((rotationDegrees % 360) + 360) % 360) + 45) / 90 * 90 % 360

    /** 旋转后图像落在屏幕方向上的逻辑宽高。 */
    val orientedWidth: Float = if (rotation % 180 == 0) imageWidth.toFloat() else imageHeight.toFloat()
    val orientedHeight: Float = if (rotation % 180 == 0) imageHeight.toFloat() else imageWidth.toFloat()

    /** 方向图 1 像素对应预览多少像素。 */
    val scale: Float = when (mode) {
        FitMode.FILL -> max(viewWidth / orientedWidth, viewHeight / orientedHeight)
        FitMode.FIT -> min(viewWidth / orientedWidth, viewHeight / orientedHeight)
    }

    /** 方向图左上角在预览中的像素偏移（FILL 时 ≤ 0，即被居中裁掉的部分）。 */
    val offsetX: Float = (viewWidth - orientedWidth * scale) / 2f
    val offsetY: Float = (viewHeight - orientedHeight * scale) / 2f

    /** 未旋转图像归一化坐标 → 预览归一化坐标。 */
    fun toView(image: NormPoint): NormPoint {
        val px = image.x * imageWidth
        val py = image.y * imageHeight
        val rx: Float
        val ry: Float
        when (rotation) {
            90 -> {
                rx = imageHeight - py
                ry = px
            }
            180 -> {
                rx = imageWidth - px
                ry = imageHeight - py
            }
            270 -> {
                rx = py
                ry = imageWidth - px
            }
            else -> {
                rx = px
                ry = py
            }
        }
        var vx = (offsetX + rx * scale) / viewWidth
        val vy = (offsetY + ry * scale) / viewHeight
        if (mirror) vx = 1f - vx
        return NormPoint(vx, vy)
    }

    /** 预览归一化坐标 → 未旋转图像归一化坐标（[toView] 的逆）。 */
    fun toImage(view: NormPoint): NormPoint {
        var vx = view.x
        if (mirror) vx = 1f - vx
        val rx = (vx * viewWidth - offsetX) / scale
        val ry = (view.y * viewHeight - offsetY) / scale
        val px: Float
        val py: Float
        when (rotation) {
            90 -> {
                px = ry
                py = imageHeight - rx
            }
            180 -> {
                px = imageWidth - rx
                py = imageHeight - ry
            }
            270 -> {
                px = imageWidth - ry
                py = rx
            }
            else -> {
                px = rx
                py = ry
            }
        }
        return NormPoint(px / imageWidth, py / imageHeight)
    }

    /** 预览归一化坐标是否落在图像可见范围内（FILL 时被裁掉的部分返回 false）。 */
    fun isInsideImage(view: NormPoint): Boolean {
        val p = toImage(view)
        return p.x >= -1e-4f && p.x <= 1.0001f && p.y >= -1e-4f && p.y <= 1.0001f
    }
}
