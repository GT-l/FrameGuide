package com.frameguide

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult
import java.io.ByteArrayOutputStream
import java.nio.ByteOrder
import kotlin.math.roundToInt

internal data class Reference(val bitmap: Bitmap, val template: Template, val notice: String)

internal fun Bitmap.thumbnail(): ByteArray {
    val ratio = minOf(1f, 384f / maxOf(width, height))
    val small = Bitmap.createScaledBitmap(this, (width*ratio).roundToInt().coerceAtLeast(1),
        (height*ratio).roundToInt().coerceAtLeast(1), true)
    return try {
        ByteArrayOutputStream().use {
            check(small.compress(Bitmap.CompressFormat.JPEG, 82, it))
            it.toByteArray()
        }
    } finally {
        if (small !== this) small.recycle()
    }
}

class PoseReader(private val context: Context) {
    private fun create(reference: Boolean, video: Boolean = false, gpu: Boolean = false): PoseLandmarker {
        val base = BaseOptions.builder().setModelAssetPath("pose.task")
        if (gpu) base.setDelegate(Delegate.GPU)
        val options = PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(base.build()).setNumPoses(if (reference) 2 else 1)
            .setOutputSegmentationMasks(reference)
            .setRunningMode(if (video) RunningMode.VIDEO else RunningMode.IMAGE).build()
        return PoseLandmarker.createFromOptions(context, options)
    }

    private val model = lazy { create(false) }

    /** 相机帧专用：VIDEO 模式配合 GPU 委托，GPU 不可用时回退到 CPU。 */
    private val stream = lazy {
        runCatching { create(false, video = true, gpu = true) }.getOrElse { create(false, video = true) }
    }
    private var lastStamp = 0L

    private fun PoseLandmarkerResult.poses() = landmarks().map { person ->
        person.map { Joint(it.x(), it.y(), it.visibility().orElse(0f)) }
    }

    @Synchronized fun read(bitmap: Bitmap): List<Joint> =
        BitmapImageBuilder(bitmap).build().use { model.value.detect(it).poses().firstOrNull().orEmpty() }

    /** 时间戳必须递增。VIDEO 模式带跟踪，比逐帧 IMAGE 推理更省。 */
    @Synchronized fun readFrame(bitmap: Bitmap, timestampMs: Long): List<Joint> {
        val stamp = maxOf(timestampMs, lastStamp + 1)
        lastStamp = stamp
        return BitmapImageBuilder(bitmap).build().use {
            stream.value.detectForVideo(it, stamp).poses().firstOrNull().orEmpty()
        }
    }

    // ImageDecoder 按 EXIF 方向解码。只在导入时启用多人和分割，避免每帧产生掩膜。
    @Synchronized internal fun importReference(uri: Uri): Reference {
        val src = ImageDecoder.createSource(context.contentResolver, uri)
        val photo = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = maxOf(info.size.width, info.size.height)
            decoder.setTargetSampleSize(1 + (longest - 1) / 1280)
        }
        fun result(joints: List<Joint>, line: List<Joint>, note: String) =
            Reference(photo, Template(photo.width, photo.height, joints, line), note)
        return try {
            val detector = create(true)
            try {
                BitmapImageBuilder(photo.copy(Bitmap.Config.ARGB_8888, false)).build().use {
                    val detection = detector.detect(it)
                    val masks = detection.segmentationMasks().orElse(emptyList())
                    try {
                        val poses = detection.poses()
                        val line = masks.singleOrNull()?.let { mask ->
                            runCatching { contour(mask) }.getOrNull()
                        }.orEmpty()
                        result(poses.singleOrNull().orEmpty(), line, quality(poses))
                    } finally {
                        masks.forEach { mask -> mask.close() }
                    }
                }
            } finally {
                detector.close()
            }
        } catch (_: Exception) {
            val joints = runCatching { read(photo.copy(Bitmap.Config.ARGB_8888, false)) }.getOrNull()
            result(joints.orEmpty(), emptyList(), if (joints.isNullOrEmpty()) "分析失败，可使用透明参考图" else "轮廓不可用，已切换到骨架")
        }
    }

    private fun contour(mask: MPImage): List<Joint> {
        val data = ByteBufferExtractor.extract(mask).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val pixels = ByteArray(mask.width * mask.height) { if (data.get(it) > .55f) -1 else 0 }
        return extractContour(mask.width, mask.height, pixels)
    }

    @Synchronized fun close() {
        if (model.isInitialized()) model.value.close()
        if (stream.isInitialized()) stream.value.close()
    }
}
