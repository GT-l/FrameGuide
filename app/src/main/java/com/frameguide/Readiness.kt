package com.frameguide

import kotlin.math.hypot

internal enum class CapturePhase { ADJUST, HOLD, READY }

/** 手动快门的提示。只从连续的新帧推进，不触发拍摄。 */
internal class Readiness {
    private var anchor: List<Joint>? = null
    private var since = 0L
    private var last = 0L

    fun clear() { anchor = null }

    fun progress(points: List<Joint>, aligned: Boolean, now: Long): Float {
        if (!aligned) {
            clear()
            return 0f
        }
        val previous = anchor
        if (previous == null || now - last !in 0 until FRAME_LIFETIME_MS ||
            previous.size != points.size || points.indices.any { i ->
                val a = previous[i]
                val b = points[i]
                a.confidence >= .6f && b.confidence >= .6f && hypot(a.x-b.x, a.y-b.y) > .035f
            }) {
            anchor = points
            since = now
        }
        last = now
        return ((now-since)/600f).coerceIn(0f,1f)
    }
}
