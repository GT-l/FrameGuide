package com.frameguide

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult
import java.io.ByteArrayOutputStream
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.hypot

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
        check(!closed) { "PoseReader 已关闭" }
        val base = BaseOptions.builder().setModelAssetPath("pose.task")
        if (gpu) base.setDelegate(Delegate.GPU)
        val options = PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(base.build()).setNumPoses(if (reference) 2 else 1)
            .setOutputSegmentationMasks(reference)
            .setRunningMode(if (video) RunningMode.VIDEO else RunningMode.IMAGE).build()
        return PoseLandmarker.createFromOptions(context, options)
    }

    private val model = lazy { create(false) }

    /** 相机帧专用：VIDEO 模式配合 GPU 委托；初始化失败或运行中异常都回退到 CPU。 */
    private var stream: PoseLandmarker? = null
    private var streamGpu = false
    @Volatile private var gpuFallback = false
    @Volatile private var closed = false
    private var lastStamp = 0L

    /** GPU 运行中失败并已回退到 CPU 时置位；调用方读一次后清除，用于提示用户。 */
    fun consumeGpuFallback(): Boolean = gpuFallback.also { gpuFallback = false }

    private fun closeQuietly(instance: PoseLandmarker?) {
        runCatching { instance?.close() }
    }

    /** 致命错误转为可控异常交给 PoseAnalyzer 处理，避免终止 CameraX 分析线程。 */
    private fun controllable(t: Throwable): Throwable =
        if (t is Exception) t else IllegalStateException("姿态分析失败", t)

    private fun ensureStream(): PoseLandmarker {
        stream?.let { return it }
        val gpu = try {
            create(false, video = true, gpu = true)
        } catch (_: Throwable) {
            // 部分设备的 GPU 委托初始化会抛 OOM / UnsatisfiedLinkError，静默回退 CPU。
            null
        }
        if (gpu != null) {
            stream = gpu
            streamGpu = true
            return gpu
        }
        val cpu = try {
            create(false, video = true)
        } catch (t: Throwable) {
            closeQuietly(gpu)
            throw controllable(t)
        }
        stream = cpu
        streamGpu = false
        gpuFallback = true
        return cpu
    }

    private fun PoseLandmarkerResult.poses() = landmarks().map { person ->
        person.map { Joint(it.x(), it.y(), it.visibility().orElse(0f)) }
    }

    @Synchronized fun read(bitmap: Bitmap): List<Joint> {
        check(!closed) { "PoseReader 已关闭" }
        return BitmapImageBuilder(bitmap).build().use { model.value.detect(it).poses().firstOrNull().orEmpty() }
    }

    /** 时间戳必须递增。VIDEO 模式带跟踪，比逐帧 IMAGE 推理更省。 */
    @Synchronized fun readFrame(bitmap: Bitmap, timestampMs: Long): List<Joint> {
        val stamp = maxOf(timestampMs, lastStamp + 1)
        lastStamp = stamp
        fun detect(landmarker: PoseLandmarker) = BitmapImageBuilder(bitmap).build().use {
            landmarker.detectForVideo(it, stamp).poses().firstOrNull().orEmpty()
        }
        return try {
            detect(ensureStream())
        } catch (t: Throwable) {
            // 运行中 GPU 异常（含 OOM / UnsatisfiedLinkError）：先关失败实例再回退 CPU 一次。
            val wasGpu = streamGpu
            val failed = stream
            stream = null
            streamGpu = false
            closeQuietly(failed)
            if (!wasGpu || closed) throw controllable(t)
            gpuFallback = true
            val cpu = try {
                create(false, video = true)
            } catch (cpuFailure: Throwable) {
                throw controllable(cpuFailure)
            }
            stream = cpu
            try {
                detect(cpu)
            } catch (detectFailure: Throwable) {
                stream = null
                closeQuietly(cpu)
                throw controllable(detectFailure)
            }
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
        var singlePerson = true
        val basic = try {
            val detector = create(true)
            try {
                BitmapImageBuilder(photo.copy(Bitmap.Config.ARGB_8888, false)).build().use {
                    val detection = detector.detect(it)
                    val masks = detection.segmentationMasks().orElse(emptyList())
                    try {
                        val poses = detection.poses()
                        singlePerson = poses.size <= 1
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
        if (!singlePerson) return basic
        val details = runCatching { referenceDetails(photo, basic.template.joints) }.getOrElse {
            DetailGeometry.reference(basic.template.joints, emptyList(), emptyList(), emptyList(), photo.width, photo.height)
        }
        return if (!details.hasGeometry) basic else basic.copy(
            template = basic.template.copy(details = details),
            notice = listOf(basic.notice, details.summary()).joinToString(" · ")
        )
    }

    /** Each detector runs once on reference import, not on CameraX analysis frames.
     * Use independent CPU models so unsupported GPU delegates cannot disable ordinary pose recognition. */
    private fun referenceDetails(photo: Bitmap, pose: List<Joint>): ReferenceDetails {
        val width = photo.width
        val height = photo.height
        val full = Rect(0, 0, width, height)
        val hands = mutableListOf<List<Joint>>()
        val faces = mutableListOf<List<Joint>>()
        val faceScores = mutableListOf<Map<String, Float>>()

        fun mapped(x: Float, y: Float, rect: Rect): Joint {
            return Joint((rect.left + x * rect.width()) / width,
                (rect.top + y * rect.height()) / height)
        }

        fun pixels(a: Joint, b: Joint) = hypot((a.x - b.x) * width, (a.y - b.y) * height)
        fun posePoint(i: Int) = pose.getOrNull(i)?.takeIf { it.confidence >= .45f }
        fun shoulderSize() = if (pose.size == 33) pixels(pose[11], pose[12]) else 0f
        fun roi(center: Joint, requested: Float): Rect? {
            if (!center.x.isFinite() || !center.y.isFinite() || center.x !in 0f..1f || center.y !in 0f..1f) return null
            val side = requested.roundToInt().coerceAtLeast(96).coerceAtMost(minOf(width, height))
            if (side < 48 || side >= minOf(width, height) * .85f) return null
            val x = (center.x * width - side / 2f).roundToInt().coerceIn(0, width - side)
            val y = (center.y * height - side / 2f).roundToInt().coerceIn(0, height - side)
            return Rect(x, y, x + side, y + side)
        }

        // BitmapImageContainer.close recycles its source. Always hand the detector an owned copy.
        fun <T> withInput(rect: Rect, detect: (MPImage) -> T): T {
            val region = if (rect == full) photo else Bitmap.createBitmap(photo, rect.left, rect.top, rect.width(), rect.height())
            val bitmap = try { region.copy(Bitmap.Config.ARGB_8888, false) } finally {
                if (region !== photo) region.recycle()
            }
            return try {
                BitmapImageBuilder(bitmap).build().use(detect)
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }

        fun handBase() = BaseOptions.builder().setModelAssetPath("hand.task").build()
        fun faceBase() = BaseOptions.builder().setModelAssetPath("face.task").build()
        if (pose.size == 33) runCatching {
            val options = HandLandmarker.HandLandmarkerOptions.builder().setBaseOptions(handBase())
                .setRunningMode(RunningMode.IMAGE).setNumHands(2).setMinHandDetectionConfidence(.45f)
                .setMinHandPresenceConfidence(.45f).build()
            HandLandmarker.createFromOptions(context, options).use { detector ->
                fun detect(rect: Rect) = withInput(rect) { image ->
                    detector.detect(image).landmarks().map { hand ->
                        hand.map { mapped(it.x(), it.y(), rect) }
                    }
                }
                hands += detect(full)
                // Full-body photos often leave hands tiny. Retry only visible unrecognized wrists in small local crops.
                for (wrist in listOf(15, 16)) {
                    if (wrist in DetailGeometry.selectHands(pose, hands, width, height)) continue
                    val center = posePoint(wrist) ?: continue
                    val tips = listOfNotNull(posePoint(wrist + 2), posePoint(wrist + 4), posePoint(wrist + 6))
                    val reach = tips.maxOfOrNull { pixels(center, it) } ?: 0f
                    val cropCenter = if (tips.isEmpty()) center else Joint(
                        (center.x + tips.map { it.x }.average().toFloat()) / 2f,
                        (center.y + tips.map { it.y }.average().toFloat()) / 2f
                    )
                    val rect = roi(cropCenter, maxOf(shoulderSize() * .9f, reach * 3f, 128f)) ?: continue
                    runCatching { detect(rect) }.getOrNull()?.forEach { candidate ->
                        // Keep a single copy of an already recognized hand even if the crop also contains it.
                        if (candidate.isNotEmpty() && hands.none {
                            it.isNotEmpty() && pixels(it[0], candidate[0]) < minOf(width, height) * .025f
                        }) hands.add(candidate)
                    }
                }
            }
        }
        runCatching {
            val options = FaceLandmarker.FaceLandmarkerOptions.builder().setBaseOptions(faceBase())
                .setRunningMode(RunningMode.IMAGE).setNumFaces(2).setMinFaceDetectionConfidence(.45f)
                .setMinFacePresenceConfidence(.45f).setOutputFaceBlendshapes(true).build()
            FaceLandmarker.createFromOptions(context, options).use { detector ->
                fun detect(rect: Rect) = withInput(rect) { image ->
                    val result = detector.detect(image)
                    val blends = result.faceBlendshapes().orElse(emptyList())
                    result.faceLandmarks().forEachIndexed { i, face ->
                        faces += face.map { mapped(it.x(), it.y(), rect) }
                        faceScores += blends.getOrNull(i).orEmpty().associate { it.categoryName() to it.score() }
                    }
                }
                detect(full)
                if (DetailGeometry.selectFace(pose, faces, width, height) == null && pose.size == 33) {
                    val nose = posePoint(0)
                    val ears = if (posePoint(7) != null && posePoint(8) != null) pixels(pose[7], pose[8]) else 0f
                    if (nose != null) roi(nose, maxOf(shoulderSize() * .95f, ears * 2.5f, 144f))?.let {
                        runCatching { detect(it) }
                    }
                }
            }
        }
        return DetailGeometry.reference(pose, hands, faces, faceScores, width, height)
    }

    private fun contour(mask: MPImage): List<Joint> {
        val data = ByteBufferExtractor.extract(mask).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val pixels = ByteArray(mask.width * mask.height) { if (data.get(it) > .55f) -1 else 0 }
        return extractContour(mask.width, mask.height, pixels)
    }

    @Synchronized fun close() {
        if (closed) return
        closed = true
        if (model.isInitialized()) closeQuietly(model.value)
        closeQuietly(stream)
        stream = null
        streamGpu = false
    }
}
