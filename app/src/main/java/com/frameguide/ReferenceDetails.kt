package com.frameguide

import kotlinx.serialization.Serializable
import kotlin.math.hypot

/** Geometry of visible features, not prediction of emotion or identity. Only extracted on import. */
@Serializable
internal enum class FaceAction(val label: String) {
    OPEN_MOUTH("张嘴"), SMILE_SHAPE("微笑口形"), CLOSED_EYES("双眼闭合"), RAISED_BROWS("眉毛抬起")
}

@Serializable
internal data class ReferenceDetails(
    val hands: List<List<Joint>> = emptyList(),
    val face: List<List<Joint>> = emptyList(),
    val handCount: Int = 0,
    val faceMesh: Boolean = false,
    val actions: List<FaceAction> = emptyList()
) {
    init {
        require(handCount in 0..2 && actions.size <= FaceAction.entries.size)
        require(hands.size <= 20 && face.size <= 20)
        require((hands + face).all { it.size in 2..64 && it.all { p ->
            p.x.isFinite() && p.y.isFinite() && p.confidence in 0f..1f
        } })
    }
    val hasGeometry get() = hands.isNotEmpty() || face.isNotEmpty()

    fun mapped(map: (Joint) -> Joint) = copy(hands = hands.map { it.map(map) }, face = face.map { it.map(map) })

    fun summary(): String = buildList {
        if (hands.isNotEmpty()) add(if (handCount > 0) "已提取${handCount}只手部骨架" else "手部粗略参考")
        if (face.isNotEmpty()) add(if (faceMesh) "已提取五官轮廓" else "面部粗略参考")
        if (actions.isNotEmpty()) add(actions.joinToString("、") { it.label })
    }.joinToString(" · ")
}

/** MediaPipe landmark topology, intentionally drawing only meaningful feature paths rather than a dense mesh. */
internal object DetailGeometry {
    private val fingers = listOf(
        intArrayOf(0, 1, 2, 3, 4), intArrayOf(0, 5, 6, 7, 8),
        intArrayOf(5, 9, 10, 11, 12), intArrayOf(9, 13, 14, 15, 16),
        intArrayOf(13, 17, 18, 19, 20), intArrayOf(17, 0)
    )
    private val faceLines = listOf(
        // Face oval, eye contours, eyebrows, nose bridge and base, outer/inner lips.
        intArrayOf(10,338,297,332,284,251,389,356,454,323,361,288,397,365,379,378,400,377,152,148,176,149,150,136,172,58,132,93,234,127,162,21,54,103,67,109,10),
        intArrayOf(33,160,158,133,153,144,33),
        intArrayOf(362,385,387,263,373,380,362),
        intArrayOf(70,63,105,66,107), intArrayOf(336,296,334,293,300),
        intArrayOf(168,6,197,195,5,4,1,2),
        intArrayOf(98,97,2,326,327),
        intArrayOf(61,185,40,39,37,0,267,269,270,409,291,375,321,405,314,17,84,181,91,146,61),
        intArrayOf(78,191,80,81,82,13,312,311,310,415,308,324,318,402,317,14,87,178,88,95,78)
    )

    private fun paths(points: List<Joint>, topology: List<IntArray>): List<List<Joint>> =
        topology.mapNotNull { indices ->
            if (indices.any { it !in points.indices }) null
            else indices.map(points::get).takeIf { path ->
                path.all { p -> p.x.isFinite() && p.y.isFinite() }
            }
        }

    private fun distance(a: Joint, b: Joint, width: Int, height: Int): Float {
        val edge = maxOf(width, height).toFloat().coerceAtLeast(1f)
        return hypot((a.x - b.x) * width / edge, (a.y - b.y) * height / edge)
    }

    /** Hand candidates must match different visible wrists of this single person. */
    fun selectHands(pose: List<Joint>, candidates: List<List<Joint>>, width: Int, height: Int): Map<Int, List<Joint>> {
        if (pose.size != 33) return emptyMap()
        val choices = mutableListOf<Triple<Int, Int, Float>>()
        val shoulderDistance = distance(pose[11], pose[12], width, height)
        val threshold = (shoulderDistance * .65f).coerceIn(.035f, .12f)
        for (wrist in listOf(15, 16)) {
            if (pose[wrist].confidence < .45f) continue
            candidates.forEachIndexed { i, hand ->
                if (hand.size == 21 && hand.all { it.x in -.1f..1.1f && it.y in -.1f..1.1f }) {
                    val d = distance(pose[wrist], hand[0], width, height)
                    if (d <= threshold) choices.add(Triple(wrist, i, d))
                }
            }
        }
        val result = mutableMapOf<Int, List<Joint>>()
        val used = mutableSetOf<Int>()
        for ((wrist, i) in choices.sortedBy { it.third }) {
            if (wrist !in result && used.add(i)) result[wrist] = candidates[i]
        }
        return result
    }

    /** Face is associated to pose nose where visible; without a reliable pose only one detected face is accepted. */
    fun selectFace(pose: List<Joint>, candidates: List<List<Joint>>, width: Int, height: Int): Int? {
        val valid = candidates.indices.filter { index ->
            val face = candidates[index]
            face.size >= 468 && face.take(468).all { it.x in -.25f..1.25f && it.y in -.25f..1.25f }
        }
        val nose = pose.getOrNull(0)?.takeIf { it.confidence >= .45f }
        if (nose == null) return valid.singleOrNull()
        return valid.minByOrNull { distance(nose, candidates[it][1], width, height) }
            ?.takeIf { distance(nose, candidates[it][1], width, height) <= .09f }
    }

    fun reference(pose: List<Joint>, handCandidates: List<List<Joint>>, faceCandidates: List<List<Joint>>,
                  faceScores: List<Map<String, Float>>, width: Int, height: Int): ReferenceDetails {
        val selected = selectHands(pose, handCandidates, width, height)
        val handPaths = listOf(15, 16).flatMap { wrist ->
            selected[wrist]?.let { paths(it, fingers) } ?: run {
                // Existing pose model exposes wrist, thumb, index and pinky. Never fabricate missing fingers.
                if (pose.size != 33) emptyList() else paths(pose, listOf(
                    intArrayOf(wrist, wrist + 6), intArrayOf(wrist, wrist + 4),
                    intArrayOf(wrist, wrist + 2), intArrayOf(wrist + 2, wrist + 4)
                )).filter { path -> path.all { it.confidence >= .55f } }
            }
        }
        val faceIndex = selectFace(pose, faceCandidates, width, height)
        val detectedFace = faceIndex?.let { paths(faceCandidates[it], faceLines) }.orEmpty()
        val facePaths = detectedFace.ifEmpty {
            // Pose Landmarker only provides coarser facial points; draw just those confident features.
            if (pose.size != 33) emptyList() else paths(pose, listOf(
                intArrayOf(7, 3, 2, 1), intArrayOf(4, 5, 6, 8), intArrayOf(2, 0, 5), intArrayOf(9, 10)
            )).filter { path -> path.all { it.confidence >= .55f } }
        }
        val scores = faceIndex?.let { faceScores.getOrNull(it) }.orEmpty()
        val actions = if (detectedFace.isEmpty()) emptyList() else faceActions(scores)
        return ReferenceDetails(handPaths, facePaths, selected.size, detectedFace.isNotEmpty(), actions)
    }

    fun faceActions(scores: Map<String, Float>): List<FaceAction> {
        fun high(name: String, threshold: Float) = scores[name]?.let { it.isFinite() && it >= threshold } == true
        return buildList {
            if (high("jawOpen", .45f)) add(FaceAction.OPEN_MOUTH)
            if (high("mouthSmileLeft", .4f) && high("mouthSmileRight", .4f)) add(FaceAction.SMILE_SHAPE)
            if (high("eyeBlinkLeft", .65f) && high("eyeBlinkRight", .65f)) add(FaceAction.CLOSED_EYES)
            if (high("browInnerUp", .55f)) add(FaceAction.RAISED_BROWS)
        }
    }
}
