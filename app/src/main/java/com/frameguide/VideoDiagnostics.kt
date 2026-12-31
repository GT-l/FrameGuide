package com.frameguide

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaRecorder
import android.util.Size
import androidx.compose.runtime.*

/** Shared across rebinds in one video screen. Older async inspections must never replace newer results. */
internal class VideoHistory {
    private var sequence = 0L
    var detail by mutableStateOf("")
        private set
    var summary by mutableStateOf("")
        private set

    fun begin(): Long {
        summary = ""
        detail = "正在启动录像"
        return ++sequence
    }

    fun update(id: Long, value: String, brief: String = "") {
        if (id != sequence) return
        detail = value
        summary = brief
    }
}

internal data class VideoLens(val logical: String, val physical: String?) {
    val label get() = "相机 $logical" + (physical?.let { " → 物理请求 $it" } ?: "")
}

internal fun videoLens(defaultId: String?, options: List<LensOption>, key: String): VideoLens? {
    if (key.isEmpty()) return defaultId?.let { VideoLens(it,null) }
    if (options.none { it.key == key }) return null
    val parts = key.split(':')
    if (parts.any { it.isBlank() }) return null
    return when {
        parts.size == 2 && parts[0] == "L" -> VideoLens(parts[1],null)
        parts.size == 3 && parts[0] == "P" -> VideoLens(parts[1],parts[2])
        else -> null
    }
}

private fun cameraReport(manager: CameraManager, id: String, size: Size): String = runCatching {
    val info = manager.getCameraCharacteristics(id)
    val ae = info.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        ?.joinToString { "${it.lower}–${it.upper}" }.orEmpty().ifBlank { "未知" }
    val map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
    val duration = runCatching {
        when {
            map == null -> "未知"
            map.getOutputSizes(MediaRecorder::class.java)?.contains(size) == false -> "未列出此尺寸"
            else -> map.getOutputMinFrameDuration(MediaRecorder::class.java,size).takeIf { it > 0 }
                ?.let { "单流理论上限约 ${1_000_000_000L / it}fps" } ?: "未知"
        }
    }.getOrDefault("未知")
    val high = runCatching {
        if (map == null) "未知" else if (size !in map.highSpeedVideoSizes) "未列出"
        else map.getHighSpeedVideoFpsRangesFor(size).joinToString { "${it.lower}–${it.upper}" }
    }.getOrDefault("未知")
    "Camera2 · $id · AE $ae\n$size · $duration · 独立高速模式 $high"
}.getOrElse { "Camera2 · $id · 无法读取" }

private fun encoderReport(size: Size, fps: Int): String = runCatching {
    val encoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { it.isEncoder && it.isHardwareAccelerated && !it.isAlias }
    listOf(MediaFormat.MIMETYPE_VIDEO_AVC,MediaFormat.MIMETYPE_VIDEO_HEVC).joinToString("\n") { mime ->
        val match = encoders.firstOrNull { codec ->
            runCatching {
                val caps = codec.getCapabilitiesForType(mime)
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface in caps.colorFormats &&
                    caps.videoCapabilities?.areSizeAndRateSupported(size.width,size.height,fps.toDouble()) == true
            }.getOrDefault(false)
        }
        "${mime.substringAfter('/').uppercase()} · ${match?.name ?: "未确认可用硬编"}"
    }
}.getOrDefault("无法查询硬件编码器")

/** Public metadata only. No extra camera opens, test recording, or codec instances. */
internal fun videoDiagnostics(context: Context, lens: VideoLens, spec: ClipSpec): String {
    val size = when (spec.quality) {
        ClipQuality.UHD -> Size(3840,2160)
        ClipQuality.FHD -> Size(1920,1080)
        ClipQuality.HD -> Size(1280,720)
    }
    val manager = context.getSystemService(CameraManager::class.java)
    val reports = listOfNotNull(lens.logical,lens.physical).distinct().map { cameraReport(manager,it,size) }
    return reports.joinToString("\n\n") + "\n\n硬编声明 · $size · ${spec.fps}fps\n" +
        encoderReport(size,spec.fps)
}
