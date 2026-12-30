package com.frameguide

import android.hardware.camera2.CaptureResult
import androidx.exifinterface.media.ExifInterface
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToLong

@Suppress("UNCHECKED_CAST")
private val cctKey: CaptureResult.Key<Int>? by lazy {
    runCatching { CaptureResult::class.java.getField("COLOR_CORRECTION_COLOR_TEMPERATURE").get(null)
        as CaptureResult.Key<Int> }.getOrNull()
}

internal data class Reading(val sensor: SensorValues, val ev: Int? = null, val ae: Int? = null,
    val af: Int? = null, val focalMm: Float? = null) {
    companion object {
        fun from(frame: CaptureResult) = Reading(SensorValues(
            frame[CaptureResult.SENSOR_SENSITIVITY],frame[CaptureResult.SENSOR_EXPOSURE_TIME],
            frame[CaptureResult.LENS_FOCUS_DISTANCE],frame[CaptureResult.LENS_APERTURE],
            frame[CaptureResult.CONTROL_AWB_MODE],cctKey?.let { frame[it] }),
            frame[CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION],frame[CaptureResult.CONTROL_AE_MODE],
            frame[CaptureResult.CONTROL_AF_MODE],frame[CaptureResult.LENS_FOCAL_LENGTH])

        fun jpeg(file: File): Reading? = runCatching {
            val data = ExifInterface(file)
            fun number(tag: String) = data.getAttributeDouble(tag,0.0).takeIf { it.isFinite() && it > 0 }
            Reading(SensorValues(number(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.toInt(),
                number(ExifInterface.TAG_EXPOSURE_TIME)?.let { (it*1e9).roundToLong() },
                aperture = number(ExifInterface.TAG_F_NUMBER)?.toFloat()),
                focalMm = number(ExifInterface.TAG_FOCAL_LENGTH)?.toFloat())
        }.getOrNull()
    }

    fun differences(request: SensorValues): List<String> = buildList {
        // EXIF uses rounded values. Missing tags give no evidence either way.
        fun differs(a: Number?, b: Number?, relative: Double, absolute: Double = 0.0) =
            a != null && b != null && abs(a.toDouble()-b.toDouble()) > maxOf(absolute,abs(a.toDouble())*relative)
        if (differs(request.iso,sensor.iso,.1)) add("ISO")
        if (differs(request.ns,sensor.ns,.1,10_000.0)) add("快门")
        if (differs(request.aperture,sensor.aperture,.05)) add("光圈")
        if (differs(request.focus,sensor.focus,.1,.05)) add("对焦")
        if (differs(request.white,sensor.white,0.0)) add("白平衡")
        if (differs(request.kelvin,sensor.kelvin,.05)) add("色温")
        if (request.iso != null && ae != null && ae != CaptureResult.CONTROL_AE_MODE_OFF) add("AE")
        if (request.focus != null && af != null && af != CaptureResult.CONTROL_AF_MODE_OFF) add("AF")
    }
}

internal data class CaptureReport(val request: Reading, val preview: Reading?, val still: Reading?,
    val exif: Reading?, val specs: SensorLimits, val rig: RigLimits, val zoom: Float, val front: Boolean) {
    fun warning() = (still?.differences(request.sensor).orEmpty()+exif?.differences(request.sensor).orEmpty())
        .distinct().joinToString("、")

    // Numeric values and fixed labels only. No URI, device ID, image description, GPS or capture time.
    fun csv() = buildString {
        appendLine("source,iso,exposure_ns,focus_diopters,aperture,awb_mode,kelvin,ev_index,ae_mode,af_mode,focal_mm")
        fun row(name: String, reading: Reading?) {
            val v = reading?.sensor
            appendLine(listOf(name,v?.iso,v?.ns,v?.focus,v?.aperture,v?.white,v?.kelvin,reading?.ev,
                reading?.ae,reading?.af,reading?.focalMm).joinToString(",") { it?.toString().orEmpty() })
        }
        row("request",request)
        row("preview",preview)
        row("still",still)
        row("jpeg_exif",exif)
        row("min",Reading(SensorValues(specs.iso?.first,specs.time?.first,0f.takeIf { specs.focus > 0 },
            specs.apertures.minOrNull(),kelvin=specs.kelvin?.first),rig.evRange.first))
        row("max",Reading(SensorValues(specs.iso?.last,specs.time?.last,specs.focus.takeIf { it>0 },
            specs.apertures.maxOrNull(),kelvin=specs.kelvin?.last),rig.evRange.last))
        appendLine("front,$front")
        appendLine("zoom,$zoom")
        appendLine("ev_step,${rig.evStep}")
        appendLine("apertures,${specs.apertures.joinToString("|")}")
        appendLine("awb_presets,${specs.whites.joinToString("|")}")
    }
}
