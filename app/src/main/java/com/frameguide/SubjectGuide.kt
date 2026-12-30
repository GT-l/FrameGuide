package com.frameguide

import kotlin.math.abs
import kotlin.math.hypot

internal enum class GuideChoice(val label: String) {
    AUTO("自动"), PORTRAIT("人像"), SCENERY("景物"), OFF("关闭指导")
}

internal enum class Subject { UNCERTAIN, NON_PERSON, PERSON }

/** Uses existing landmarks in the final crop. Absence of pose never identifies a specific object. */
internal class SubjectGuide {
    private var since = 0L
    private var frames = 0
    private var last = -1L
    private var anchor: Joint? = null
    private var stable = false
    private var quietSince: Long? = null

    fun observe(points: List<Joint>, now: Long): Subject {
        if (last >= 0 && now - last !in 0 until FRAME_LIFETIME_MS) {
            frames = 0
            stable = false
            quietSince = null
        }
        last = now
        val threshold = if (stable) .62f else .78f
        fun point(i: Int) = points.getOrNull(i)?.takeIf {
            it.confidence >= threshold && it.x in 0f..1f && it.y in 0f..1f
        }
        val face = point(0)
        val left = point(11)
        val right = point(12)
        if (face != null && left != null && right != null) {
            val width = abs(left.x - right.x)
            val height = (left.y + right.y) / 2 - face.y
            // Shoulder span times face-to-shoulder height, not a box inflated by stray limbs.
            if (width >= (if (stable) .10f else .14f) && height >= .04f &&
                width * height >= (if (stable) .009f else .015f) &&
                abs(face.x - (left.x + right.x) / 2) <= width * .75f) {
                quietSince = null
                val old = anchor
                if (frames == 0 || old == null || hypot(face.x-old.x,face.y-old.y) > .12f) {
                    since = now
                    frames = 0
                    stable = false
                }
                anchor = face
                frames++
                if (frames >= 3 && now - since >= 300) stable = true
                return if (stable) Subject.PERSON else Subject.UNCERTAIN
            }
        }
        // Remove stale advice immediately. Re-enter only after fresh evidence.
        frames = 0
        stable = false
        if (quietSince == null) quietSince = now
        return if (now - checkNotNull(quietSince) >= 500) Subject.NON_PERSON else Subject.UNCERTAIN
    }

}
