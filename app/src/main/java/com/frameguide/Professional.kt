package com.frameguide

import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest as R
import androidx.camera.camera2.interop.*
import androidx.camera.core.Camera
import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.util.concurrent.Executor
import kotlin.math.*

internal data class SensorLimits(
    val iso: IntRange? = null, val time: LongRange? = null, val focus: Float = 0f,
    val apertures: List<Float> = emptyList(), val whites: List<Int> = emptyList(),
    val kelvin: IntRange? = null
)
internal data class SensorValues(
    val iso: Int? = null, val ns: Long? = null, val focus: Float? = null,
    val aperture: Float? = null, val white: Int? = null, val kelvin: Int? = null
) {
    fun constrained(l: SensorLimits): SensorValues {
        val manual = (iso != null || ns != null || aperture != null && l.apertures.size > 1 && aperture in l.apertures) && l.iso != null && l.time != null
        val k = if (kelvin != null && l.kelvin != null) kelvin.coerceIn(l.kelvin) else null
        return SensorValues(
            if (manual) (iso ?: 100).coerceIn(l.iso!!) else null,
            if (manual) (ns ?: 10_000_000L).coerceIn(l.time!!) else null,
            focus?.takeIf { l.focus > 0 && it.isFinite() }?.coerceIn(0f,l.focus),
            aperture?.takeIf { manual && l.apertures.size > 1 && it in l.apertures },
            white?.takeIf { k == null && it in l.whites },k)
    }
}

private val presets = mapOf(R.CONTROL_AWB_MODE_DAYLIGHT to "日光",R.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT to "阴天",
    R.CONTROL_AWB_MODE_INCANDESCENT to "白炽灯",R.CONTROL_AWB_MODE_FLUORESCENT to "荧光灯",R.CONTROL_AWB_MODE_SHADE to "阴影")

// Android 16 exposes calibrated CCT on selected cameras. Never synthesize uncalibrated RGB gains.
@Suppress("UNCHECKED_CAST")
private fun C.temperature(): Pair<R.Key<Int>,IntRange>? = runCatching {
    val key = R::class.java.getField("COLOR_CORRECTION_COLOR_TEMPERATURE").get(null) as R.Key<Int>
    val range = C::class.java.getField("COLOR_CORRECTION_COLOR_TEMPERATURE_RANGE").get(null) as C.Key<android.util.Range<Int>>
    val modes = C::class.java.getField("COLOR_CORRECTION_AVAILABLE_MODES").get(null) as C.Key<IntArray>
    val cct = R::class.java.getField("COLOR_CORRECTION_MODE_CCT").getInt(null)
    val bounds = get(range) ?: return null
    if (key !in availableCaptureRequestKeys || get(modes)?.contains(cct) != true || bounds.lower >= bounds.upper) return null
    key to (bounds.lower..bounds.upper)
}.getOrNull()

private fun C.readLimits(temp: IntRange?): SensorLimits {
    val keys = availableCaptureRequestKeys
    val manual = get(C.REQUEST_AVAILABLE_CAPABILITIES)?.contains(C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true &&
        R.SENSOR_SENSITIVITY in keys && R.SENSOR_EXPOSURE_TIME in keys && R.CONTROL_AE_MODE in keys &&
        get(C.CONTROL_AE_AVAILABLE_MODES)?.contains(R.CONTROL_AE_MODE_OFF) == true
    val iso = get(C.SENSOR_INFO_SENSITIVITY_RANGE)?.takeIf { manual && it.lower > 0 && it.upper > it.lower }
    val time = get(C.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.takeIf { manual && it.lower > 0 && it.upper > it.lower }
    val focus = get(C.LENS_INFO_MINIMUM_FOCUS_DISTANCE)?.takeIf {
        R.LENS_FOCUS_DISTANCE in keys && R.CONTROL_AF_MODE in keys &&
            get(C.CONTROL_AF_AVAILABLE_MODES)?.contains(R.CONTROL_AF_MODE_OFF) == true
    } ?: 0f
    val stops = get(C.LENS_INFO_AVAILABLE_APERTURES)?.filter { it > 0f }?.distinct().orEmpty()
    val wb = get(C.CONTROL_AWB_AVAILABLE_MODES)?.toList().orEmpty()
    return SensorLimits(iso?.let { it.lower..it.upper },time?.let { it.lower..it.upper },focus,
        stops.takeIf { it.size == 1 || manual && R.LENS_APERTURE in keys }.orEmpty(),
        wb.filter { R.CONTROL_AWB_MODE in keys && it in presets },
        temp.takeIf { R.CONTROL_AWB_MODE_OFF in wb && R.CONTROL_AWB_MODE in keys && R.COLOR_CORRECTION_MODE in keys })
}

internal fun exposureTimeLabel(ns: Long): String =
    if (ns in 1..499999999) "1/${(1e9/ns).roundToLong()} s" else "${(ns/1e9f).zoomLabel()} s"

internal fun SensorValues.measuredLabel() = listOfNotNull(
    iso?.let { "ISO $it" },ns?.let(::exposureTimeLabel),aperture?.let { "ƒ/${it.zoomLabel()}" }
).joinToString(" · ")

internal class ProControl(private val rig: CameraRig) {
    var limits by mutableStateOf(SensorLimits())
        private set
    var values by mutableStateOf(SensorValues())
        private set
    var applying by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var latest by mutableStateOf<Reading?>(null)
        private set
    val observed get() = latest?.sensor ?: SensorValues()
    var mismatch by mutableStateOf("")
        private set
    private var previousDiff = ""
    fun observe(frame: Reading) {
        latest = frame
        val diff = if (applying) "" else frame.differences(values).joinToString("、")
        mismatch = if (diff == previousDiff) diff else ""
        previousDiff = diff
    }
    private var previousLens: String? = null
    private var previousValues = SensorValues()
    private var submit: ((SensorValues)->Unit)? = null
    private var sequence = 0
    fun change(v: SensorValues) {
        val next = v.constrained(limits)
        if (next.iso != null || next.aperture != null) {
            rig.adjustEv(0)
            if (rig.flash != FlashChoice.OFF) rig.chooseFlash(FlashChoice.OFF)
        }
        mismatch = ""
        previousDiff = ""
        values = next
        submit?.invoke(next)
    }
    fun reset() {
        previousLens = null
        previousValues = SensorValues()
        latest = null
        if (values != SensorValues()) change(SensorValues())
        rig.adjustEv(0)
    }

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    fun attach(camera: Camera, manager: CameraManager, lens: String, main: Executor): () -> Unit {
        val control = Camera2CameraControl.from(camera.cameraControl)
        val id = if (lens.startsWith("P:")) lens.substringAfterLast(':') else Camera2CameraInfo.from(camera.cameraInfo).cameraId
        val chars = manager.getCameraCharacteristics(id)
        val temp = chars.temperature()
        limits = chars.readLimits(temp?.second)
        status = ""
        submit = { v ->
            val token = ++sequence
            applying = true
            status = "正在设置…"
            fun reject() {
                if (token != sequence) return
                values = SensorValues()
                applying = false
                status = "镜头拒绝参数，请检查曝光或切换镜头"
                runCatching { control.clearCaptureRequestOptions() }
            }
            try {
                val b = CaptureRequestOptions.Builder()
                if (v.iso != null) {
                    b.setCaptureRequestOption(R.CONTROL_AE_MODE,R.CONTROL_AE_MODE_OFF)
                    b.setCaptureRequestOption(R.SENSOR_SENSITIVITY,v.iso)
                    b.setCaptureRequestOption(R.SENSOR_EXPOSURE_TIME,checkNotNull(v.ns))
                }
                v.focus?.let {
                    b.setCaptureRequestOption(R.CONTROL_AF_MODE,R.CONTROL_AF_MODE_OFF)
                    b.setCaptureRequestOption(R.LENS_FOCUS_DISTANCE,it)
                }
                v.aperture?.let { b.setCaptureRequestOption(R.LENS_APERTURE,it) }
                v.white?.let { b.setCaptureRequestOption(R.CONTROL_AWB_MODE,it) }
                v.kelvin?.let {
                    b.setCaptureRequestOption(R.CONTROL_AWB_MODE,R.CONTROL_AWB_MODE_OFF)
                    b.setCaptureRequestOption(R.COLOR_CORRECTION_MODE,R::class.java.getField("COLOR_CORRECTION_MODE_CCT").getInt(null))
                    b.setCaptureRequestOption(checkNotNull(temp).first,it)
                }
                val future = control.setCaptureRequestOptions(b.build())
                future.addListener({
                    if (sequence == token) try {
                        future.get()
                        applying = false
                        status = if (v == SensorValues()) "" else "参数已提交"
                    } catch (_: Exception) { reject() }
                },main)
            } catch (_: Exception) { reject() }
        }
        // Rebinding the GPU pipeline must not silently discard manual settings.
        if (previousLens == id && previousValues != SensorValues()) change(previousValues)
        else if (previousLens != null && previousLens != id) rig.adjustEv(0)
        previousLens = null
        previousValues = SensorValues()
        return {
            previousLens = id
            previousValues = values
            latest = null
            sequence++
            applying = false
            submit = null
            if (values != SensorValues()) runCatching { control.clearCaptureRequestOptions() }
            values = SensorValues()
            mismatch = ""
            previousDiff = ""
            limits = SensorLimits()
            status = ""
        }
    }
}

@Composable internal fun ProTray(rig: CameraRig, info: PhotoInfo, lens: (String)->Unit, done: ()->Unit) {
    val p = rig.pro
    val l = p.limits
    val v = p.values
    Strip {
        Text("专业 · 传感器",color = gold)
        TextButton({ p.reset() }) { Text("恢复自动") }
        TextButton(done) { Text("收起") }
    }
    if (p.mismatch.isNotEmpty()) Note("预览实测与设置不同 · ${p.mismatch}")
    else if (p.status.isNotEmpty()) Note(p.status)
    info.lastCapture?.let { report ->
        val value = report.exif?.sensor?.measuredLabel().orEmpty()
        Note(if (value.isEmpty()) "上次专业拍摄未提供曝光 EXIF" else "上次原图 · $value")
    }
    p.observed.measuredLabel().takeIf { it.isNotEmpty() }?.let { Note("预览实测 · $it") }
    if (info.limits.lenses.size > 1) Strip {
        for (item in info.limits.lenses) Segment(item.label,item.key == info.effective.lens) { lens(item.key) }
    }
    if (l.iso != null && l.time != null) {
        Strip {
            Segment("自动曝光",v.iso == null) { p.change(v.copy(iso = null,ns = null,aperture = null)) }
            Segment("手动曝光",v.iso != null) { p.change(v.copy(iso = v.iso ?: p.observed.iso ?: 100,ns = v.ns ?: p.observed.ns)) }
        }
        if (v.iso != null) {
            Note("ISO ${l.iso.first}–${l.iso.last} · ${exposureTimeLabel(l.time.first)} 至 ${exposureTimeLabel(l.time.last)}")
            LogSlider("ISO ${v.iso}",v.iso.toLong(),l.iso.first.toLong()..l.iso.last.toLong()) { p.change(v.copy(iso = it.toInt())) }
            val ns = checkNotNull(v.ns)
            LogSlider("快门 ${exposureTimeLabel(ns)}",ns,l.time) { p.change(v.copy(ns = it)) }
            Note("手动曝光时停用 EV 和闪光灯")
        }
    } else Note("当前镜头仅支持自动曝光")
    if (v.iso == null && rig.evSupported) {
        Text(rig.evLabel)
        Slider(rig.ev.toFloat(),{ rig.adjustEv(it.roundToInt()) },valueRange = rig.limits.evRange.run { first.toFloat()..last.toFloat() })
    }
    Strip {
        Segment("自动白平衡",v.white == null && v.kelvin == null) { p.change(v.copy(white = null,kelvin = null)) }
        for (wb in l.whites) Segment(presets.getValue(wb),v.white == wb) { p.change(v.copy(white = wb,kelvin = null)) }
        if (l.kelvin != null) Segment("色温 K",v.kelvin != null) { p.change(v.copy(kelvin = v.kelvin ?: 5000)) }
    }
    if (l.kelvin != null && v.kelvin != null) {
        Text("${v.kelvin} K")
        Slider(v.kelvin.toFloat(),{ p.change(v.copy(kelvin = it.roundToInt())) },valueRange = l.kelvin.run { first.toFloat()..last.toFloat() })
    }
    if (l.focus > 0f) {
        Strip {
            Segment("AF",v.focus == null) { p.change(v.copy(focus = null)) }
            Segment("MF",v.focus != null) { p.change(v.copy(focus = v.focus ?: p.observed.focus ?: 0f)) }
            v.focus?.let { Text(if (it == 0f) "∞" else "${it.zoomLabel()} D") }
        }
        if (v.focus != null) Slider(v.focus,{ p.change(v.copy(focus = it)) },valueRange = 0f..l.focus)
    } else Note("当前镜头无手动对焦")
    if (l.apertures.size == 1) Note("固定光圈 ƒ/${l.apertures.first().zoomLabel()}")
    else if (l.apertures.size > 1) Strip {
        Segment("自动光圈",v.aperture == null) { p.change(v.copy(aperture = null)) }
        for (a in l.apertures) Segment("ƒ/${a.zoomLabel()}",v.aperture == a) { p.change(v.copy(aperture = a,iso = v.iso ?: p.observed.iso ?: 100,ns = v.ns ?: p.observed.ns)) }
    }
}

@Composable private fun LogSlider(title: String, value: Long, range: LongRange, change: (Long)->Unit) {
    Text(title)
    Slider(ln(value.toDouble()).toFloat(),{ change(exp(it.toDouble()).roundToLong().coerceIn(range)) },
        valueRange = ln(range.first.toDouble()).toFloat()..ln(range.last.toDouble()).toFloat())
}
