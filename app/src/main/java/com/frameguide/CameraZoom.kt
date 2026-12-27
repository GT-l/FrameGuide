package com.frameguide

import android.hardware.camera2.CameraCharacteristics
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.math.*

internal fun Float.zoomLabel() = String.format(Locale.ROOT,"%.2f",this).trimEnd('0').trimEnd('.')

internal data class ZoomRange(val min: Float, val max: Float) {
    init { require(min > 0 && min <= max && max.isFinite()) }
    val presets = buildList<Float> {
        add(min)
        for (stop in listOf(1f,2f,3f,5f)) if (stop > min && stop <= max) add(stop)
        if (last() < max && (size == 1 || max < 5 && size < 5)) add(max)
    }

    // 对数刻度使 1→2 和 2→4 的拨动距离相同。
    fun fraction(value: Float) = if (min == max) 0f else
        ln(value.coerceIn(min,max)/min) / ln(max/min)
    fun at(fraction: Float) = when {
        fraction <= 0f -> min
        fraction >= 1f -> max
        else -> min * (max/min).pow(fraction)
    }
}

/** 跟随约 30 fps 的预览节奏，屏幕高刷时不重复提交同一帧。 */
internal class ZoomTransition(private val from: Float, private val to: Float) {
    private val steps = (8 + 3 * abs(log2(to/from))).roundToInt().coerceIn(8,15)
    val durationMs = steps * 33

    fun valueAt(progress: Float): Float {
        val index = (progress * steps).roundToInt().coerceIn(0,steps)
        if (index == 0) return from
        if (index == steps) return to
        val t = index.toFloat()/steps
        val eased = t*t*(3f-2f*t)
        return (from*(to/from).pow(eased)).coerceIn(minOf(from,to),maxOf(from,to))
    }
}

internal fun equivalentMm(focal: Float, width: Float, height: Float): Float? {
    if (listOf(focal,width,height).any { it <= 0 || !it.isFinite() }) return null
    return (focal * hypot(36f,24f) / hypot(width,height)).takeIf { it.isFinite() && it > 0 }
}

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
private fun Camera.baseMm(): Float? {
    val info = Camera2CameraInfo.from(cameraInfo)
    val sensor = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
    val focal = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        ?.firstOrNull() ?: return null
    return equivalentMm(focal,sensor.width,sensor.height)
}

private typealias ApplyZoom = (Float, (Boolean) -> Unit) -> Unit

/** 只在主线程操作。每个朝向保留独立倍率，拍照与录像交接时只替换底层控制。 */
internal class CameraZoom(
    private val changed: () -> Unit = {},
    private val message: (String) -> Unit = {}
) {
    var ratio by mutableFloatStateOf(1f)
        private set
    var range by mutableStateOf<ZoomRange?>(null)
        private set
    var baseMm by mutableStateOf<Float?>(null)
        private set
    private var waiting by mutableStateOf(false)
    val pending get() = waiting || motion != null
    val available get() = range?.let { it.max > it.min } == true
    private var apply: ApplyZoom? = null
    private var confirmed = 1f
    private var generation = 0L
    private var binding: Any? = null
    private var motion by mutableStateOf<Job?>(null)

    fun bind(camera: Camera, main: Executor, settled: () -> Unit = {}): () -> Unit {
        val state = camera.cameraInfo.zoomState.value
        val bounds = state?.let { runCatching { ZoomRange(it.minZoomRatio,it.maxZoomRatio) }.getOrNull() }
            ?: ZoomRange(1f,1f)
        return attach(bounds,state?.zoomRatio ?: 1f,runCatching { camera.baseMm() }.getOrNull()) { value, done ->
            val future = camera.cameraControl.setZoomRatio(value)
            future.addListener({
                val success = runCatching { future.get() }.isSuccess
                if (!future.isCancelled) settled()
                done(success)
            },main)
        }
    }

    fun attach(bounds: ZoomRange, initial: Float, mm: Float?, control: ApplyZoom): () -> Unit {
        motion?.cancel()
        generation++
        val token = Any()
        binding = token
        apply = control
        range = bounds
        baseMm = mm
        waiting = false
        confirmed = initial
        val target = ratio
        ratio = initial
        restore(target)
        return {
            if (binding === token) {
                binding = null
                motion?.cancel()
                generation++
                apply = null
                range = null
                baseMm = null
                waiting = false
            }
        }
    }

    fun restore(value: Float) {
        if (!value.isFinite() || value <= 0) return
        motion?.cancel()
        val bounds = range
        if (bounds == null) {
            ratio = value
        } else {
            val limited = value.coerceIn(bounds.min,bounds.max)
            if (limited != value) message("当前镜头已调整到 ${limited.zoomLabel()}×")
            request(limited)
        }
    }

    fun set(value: Float) {
        motion?.cancel()
        if (value.isFinite()) range?.let { request(value.coerceIn(it.min,it.max)) }
    }

    fun switchTo(scope: CoroutineScope, stop: Float) {
        motion?.cancel()
        val limits = range ?: return
        val target = stop.coerceIn(limits.min,limits.max)
        if (target == ratio) return
        val transition = ZoomTransition(ratio,target)
        val job = scope.launch {
            animate(0f,1f,animationSpec = tween(transition.durationMs,easing = LinearEasing)) { progress,_ ->
                request(transition.valueAt(progress))
            }
        }
        motion = job
        job.invokeOnCompletion { if (motion === job) motion = null }
    }

    private fun request(value: Float) {
        val control = apply ?: return
        if (ratio == value) return
        val ticket = ++generation
        ratio = value
        waiting = true
        changed()
        fun complete(success: Boolean) {
            // CameraX 会取消被后续手势取代的请求。旧会话与旧帧不能回写新倍率。
            if (ticket != generation) return
            waiting = false
            if (success) confirmed = value else {
                motion?.cancel()
                ratio = confirmed
                changed()
                message("变焦未生效，请重试")
            }
        }
        try { control(value,::complete) } catch (_: Exception) { complete(false) }
    }
}
