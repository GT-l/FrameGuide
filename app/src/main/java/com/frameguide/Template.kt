package com.frameguide

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class Placement(
    val dx: Float = 0f, val dy: Float = 0f, val zoom: Float = 1f,
    val mirror: Boolean = false, val opacity: Float = .65f
) {
    fun move(x: Float, y: Float, scale: Float) = copy(
        dx = (dx + x).coerceIn(-.8f, .8f), dy = (dy + y).coerceIn(-.8f, .8f),
        zoom = (zoom * scale).coerceIn(.25f, 3f)
    )
}

internal enum class Layer(val label: String) { PHOTO("原图"), OUTLINE("轮廓"), BONES("骨架") }
internal val categories = listOf("站姿", "坐姿", "半身", "全身", "配方")

@Serializable
internal data class Template(
    val width: Int, val height: Int, val joints: List<Joint>,
    val outline: List<Joint> = emptyList(), val place: Placement = Placement(),
    val details: ReferenceDetails = ReferenceDetails()
) {
    init {
        require(width > 0 && height > 0 && (joints.isEmpty() || joints.size == 33))
        require(outline.size <= 2048 && place.zoom in .25f..3f && place.opacity in .1f..1f)
    }

    private fun mapper(w: Int, h: Int): (Joint) -> Joint {
        val t = PreviewTransform(width, height, w.coerceAtLeast(1), h.coerceAtLeast(1),
            mirror = place.mirror, mode = FitMode.FIT)
        return { p ->
            val q = t.toView(NormPoint(p.x, p.y))
            val x = .5f + place.dx + (q.x - .5f) * place.zoom
            val y = .5f + place.dy + (q.y - .5f) * place.zoom
            Joint(x, y, if (x in 0f..1f && y in 0f..1f) p.confidence else 0f)
        }
    }

    fun projectDetails(w: Int, h: Int) = details.mapped(mapper(w, h))

    fun projectTo(w: Int, h: Int, front: Boolean): Pair<List<Joint>, List<Joint>> {
        val map = mapper(w, h)
        val target = joints.indices.map { i ->
            val swap = place.mirror != front && i in 11..32
            map(joints[if (!swap) i else if (i % 2 == 0) i - 1 else i + 1])
        }
        return target to outline.map(map)
    }

    fun encode() = Json.encodeToString(serializer(), this)

    companion object {
        // 同一格式内允许新增可选元数据；未知主版本仍不可套用。
        private val decoder = Json { ignoreUnknownKeys = true }

        fun decode(version: Int, data: String): Template {
            require(version == 1) { "模板版本不兼容" }
            return decoder.decodeFromString(serializer(), data)
        }
    }
}

internal fun quality(poses: List<List<Joint>>): String = when {
    poses.isEmpty() -> "未识别到人物，可使用透明参考图"
    poses.size > 1 -> "检测到多人，请裁剪为单人后重新导入"
    poses.single().count { it.confidence >= .6f } < 12 -> "置信度低，建议换张清晰的照片"
    listOf(11,12,15,16,23,24,27,28).any { poses.single()[it].confidence < .6f } ->
        "部分关节被遮挡或出框，仅比较可见部分"
    else -> "已提取单人姿势"
}

// 手工绘制的归一化示例。未定义的位置不提供指导。
internal fun preset(seated: Boolean): Template {
    val p = MutableList(33) { Joint(0f, 0f, 0f) }
    p[0] = Joint(.5f, .12f)
    for (i in 0..1) {
        val sign = if (i == 0) 1 else -1
        fun point(index: Int, x: Float, y: Float) { p[index+i] = Joint(.5f + sign*x, y) }
        point(11, .145f, .25f)
        point(13, .20f, .405f)
        point(15, if (seated) .14f else .26f, .54f)
        point(23, .105f, .52f)
        point(25, if (seated) .18f else .12f, if (seated) .57f else .72f)
        point(27, .16f, if (seated) .80f else .92f)
        point(31, .21f, if (seated) .83f else .95f)
    }
    return Template(2, 3, p)
}
