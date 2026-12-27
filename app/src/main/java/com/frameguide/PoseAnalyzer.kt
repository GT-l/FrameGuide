package com.frameguide

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy

/** 和参考图共用单线程执行器，同步推理结束前由 CameraX 保留最新的下一帧。 */
internal class PoseAnalyzer(
    private val detect: (ImageProxy) -> List<Joint>,
    private val onFrame: (FrameResult) -> Unit,
    private val onFailure: () -> Unit,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
    private val accept: (Long) -> Boolean = { true }
) : ImageAnalysis.Analyzer {
    private var failed = false

    override fun analyze(image: ImageProxy) {
        try {
            if (failed) return
            val started = nowMs()
            if (!accept(started)) return
            val timestamp = image.imageInfo.timestamp
            val joints = detect(image)
            onFrame(FrameResult(timestamp, started, joints))
        } catch (_: Exception) {
            // 停止反复初始化失败的模型，仍允许拍照，重试时创建新分析器。
            failed = true
            onFailure()
        } finally {
            image.close()
        }
    }
}

internal fun PoseReader.detectFrame(image: ImageProxy, viewWidth: Int, viewHeight: Int,
    front: Boolean, longEdge: Int, onImage: (Bitmap, List<Joint>) -> Unit
): List<Joint> {
    // toBitmap() 返回完整缓冲区，不包含 cropRect 和 rotationDegrees 的变换。
    val crop = image.cropRect
    val rotation = Matrix().apply { setRotate(image.imageInfo.rotationDegrees.toFloat()) }
    val scale = minOf(1f, longEdge.toFloat()/maxOf(crop.width(),crop.height()))
    rotation.postScale(scale, scale)
    val raw = image.toBitmap()
    try {
        val upright = Bitmap.createBitmap(
            raw, crop.left, crop.top, crop.width(), crop.height(), rotation, scale < 1f
        )
        try {
            val transform = PreviewTransform(upright.width, upright.height, viewWidth, viewHeight, mirror = front)
            val joints = transform.projectPose(read(upright))
            onImage(upright, joints)
            return joints
        } finally {
            if (upright !== raw) upright.recycle()
        }
    } finally {
        raw.recycle()
    }
}
