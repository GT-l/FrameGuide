package com.frameguide

/** CameraX 时间戳仅在一次绑定内比较，耗时另用 elapsedRealtime 计算。 */
internal data class FrameResult(
    val timestampNs: Long,
    val startedMs: Long,
    val joints: List<Joint>
)

internal const val FRAME_LIFETIME_MS = 500L

/** 仅在主线程调用。过期帧也推进时间戳，避免排队的旧结果覆盖它。 */
internal class FrameGate {
    private var latestNs: Long? = null

    fun accept(frame: FrameResult, nowMs: Long): Boolean {
        if (latestNs?.let { frame.timestampNs <= it } == true) return false
        latestNs = frame.timestampNs
        return nowMs - frame.startedMs in 0 until FRAME_LIFETIME_MS
    }
}

/** 输入已经按 CameraX 的共享裁剪框裁剪并转正。仅处理像素取整造成的比例差。 */
internal fun PreviewTransform.projectPose(joints: List<Joint>): List<Joint> = joints.map { joint ->
    val point = toView(NormPoint(joint.x, joint.y))
    val visible = point.x in 0f..1f && point.y in 0f..1f
    Joint(point.x, point.y, if (visible) joint.confidence else 0f)
}
