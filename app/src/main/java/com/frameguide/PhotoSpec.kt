package com.frameguide

import android.hardware.camera2.CameraCharacteristics
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt

/**
 * 静态照片的输出规格。默认保持原有行为：默认分辨率、JPEG、默认镜头。
 * RAW 与 HDR 都占用独立的输出格式，同时请求时以 RAW 为准。
 */
internal data class PhotoSpec(
    val highRes: Boolean = false,
    val raw: Boolean = false,
    val hdr: Boolean = false,
    /** 空串为默认镜头；"L:<逻辑镜头 id>" 或 "P:<逻辑镜头 id>:<物理镜头 id>"。 */
    val lens: String = ""
) {
    fun normalized(): PhotoSpec = if (raw && hdr) copy(hdr = false) else this
}

// Ultra HDR 自带 XMP 和增益图，保留容器原样，避免与实况目录冲突。
internal fun PhotoSpec.plans(live: Boolean): List<Pair<PhotoSpec, Boolean>> {
    val requested = normalized()
    val normal = requested.copy(highRes = false)
    val jpeg = PhotoSpec(lens = lens)
    return buildList {
        if (live && !requested.hdr) {
            add(requested to true)
            add(normal to true)
            add(jpeg to true)
        }
        add(requested to false)
        add(normal to false)
        add(jpeg to false)
        add(PhotoSpec() to false)
    }.distinct()
}

internal data class LensOption(val key: String, val label: String)

internal data class PhotoLimits(
    val raw: Boolean = false,
    val hdr: Boolean = false,
    val lenses: List<LensOption> = emptyList()
)

/** 绑定后回填给界面：镜头支持哪些输出格式、有哪些镜头可选、实际输出分辨率。 */
internal class PhotoInfo {
    var limits by mutableStateOf(PhotoLimits())
    var effective by mutableStateOf(PhotoSpec())
    var liveStatus by mutableStateOf("")
    var actual by mutableStateOf("")
}

internal object PhotoCapability {
    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun cameraId(info: CameraInfo): String? =
        runCatching { Camera2CameraInfo.from(info).cameraId }.getOrNull()

    /** 用等效 35mm 焦距给镜头命名；拿不到传感器尺寸时退回物理焦距。 */
    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun label(info: CameraInfo, physical: Boolean): String {
        val fallback = if (physical) "物理镜头" else "镜头"
        val camera = runCatching { Camera2CameraInfo.from(info) }.getOrNull()
            ?: return fallback
        val focal = runCatching { camera.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS) }
            .getOrNull()?.firstOrNull() ?: return fallback
        val size = runCatching { camera.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) }.getOrNull()
        val mm = size?.let { equivalentMm(focal, it.width, it.height) } ?: focal
        if (!mm.isFinite() || mm <= 0) return fallback
        return "${mm.roundToInt()}mm" + if (physical) "·物理" else ""
    }

    /** 当前朝向可选的镜头：默认镜头、每个逻辑镜头，以及逻辑镜头下的物理镜头。 */
    fun lenses(provider: ProcessCameraProvider, front: Boolean): List<LensOption> {
        val facing = if (front) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        val base = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        // 默认选择器已经选中的那台相机不再重复列出，否则「默认」与它指向同一个镜头。
        val defaultId = runCatching { provider.getCameraInfo(base) }.getOrNull()?.let { cameraId(it) }
        val all = runCatching { provider.availableCameraInfos }.getOrNull().orEmpty()
            .filter { runCatching { it.lensFacing == facing }.getOrDefault(false) }
        val options = LinkedHashMap<String, LensOption>()
        options[""] = LensOption("", "默认")
        for (info in all) {
            val id = cameraId(info) ?: continue
            if (id != defaultId) options["L:$id"] = LensOption("L:$id", label(info, false))
            for (physical in runCatching { info.physicalCameraInfos }.getOrNull().orEmpty()) {
                val pid = cameraId(physical) ?: continue
                options["P:$id:$pid"] = LensOption("P:$id:$pid", label(physical, true))
            }
        }
        return options.values.toList()
    }

    /** 按镜头标识生成选择器：先按逻辑镜头 id 过滤，再按需指定物理镜头。 */
    fun selector(base: CameraSelector, key: String): CameraSelector {
        val parts = if (key.isEmpty()) emptyList() else key.split(":")
        if (parts.any { it.isBlank() } ||
            !(parts.size == 2 && parts[0] == "L" || parts.size == 3 && parts[0] == "P")) return base
        val cameraId = parts[1]
        val builder = CameraSelector.Builder().addCameraFilter { infos ->
            infos.filter { cameraId(it) == cameraId }
        }
        if (parts.size == 3) builder.setPhysicalCameraId(parts[2])
        return builder.build()
    }

    fun capture(spec: PhotoSpec, live: Boolean = false): ImageCapture {
        val builder = ImageCapture.Builder()
        if (spec.highRes && !live && !spec.raw && !spec.hdr) {
            builder.setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setJpegQuality(98)
        }
        if (spec.highRes) builder.setResolutionSelector(
            ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
                .build()
        )
        builder.setOutputFormat(when {
            spec.raw -> ImageCapture.OUTPUT_FORMAT_RAW_JPEG
            spec.hdr -> ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR
            else -> ImageCapture.OUTPUT_FORMAT_JPEG
        })
        return builder.build()
    }
}
