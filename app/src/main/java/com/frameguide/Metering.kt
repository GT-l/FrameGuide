package com.frameguide

import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest as R
import android.hardware.camera2.CaptureResult as F
import android.hardware.camera2.TotalCaptureResult
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.camera.camera2.interop.*
import androidx.camera.core.*
import androidx.camera.view.PreviewView
import java.util.concurrent.Executor

/** One feed per preview, including video. No frame copies or extra camera streams. */
internal class MeterFeed {
    @Volatile var observe: ((TotalCaptureResult) -> Unit)? = null
}

internal data class LockState(val af: Boolean = false, val ae: Boolean = false) {
    val any get() = af || ae
    val label get() = when {
        af && ae -> "对焦和曝光已锁定"
        af -> "仅对焦锁定"
        ae -> "仅曝光锁定"
        else -> "锁定未确认"
    }
}

internal fun confirmedLocks(af: Boolean, ae: Boolean, afState: Int?, aeState: Int?, locked: Boolean?) =
    LockState(af && afState == F.CONTROL_AF_STATE_FOCUSED_LOCKED,
        ae && locked == true && aeState == F.CONTROL_AE_STATE_LOCKED)

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
internal fun CameraRig.bindTo(
    camera: Camera, capture: ImageCapture?, view: PreviewView, main: Executor, lensId: String?,
    feed: MeterFeed, physical: String? = null
): () -> Unit {
    val info = camera.cameraInfo
    val control = camera.cameraControl
    val interop = runCatching { Camera2CameraControl.from(control) }.getOrNull()
    val chars = runCatching {
        view.context.getSystemService(CameraManager::class.java)
            .getCameraCharacteristics(physical ?: Camera2CameraInfo.from(info).cameraId)
    }.getOrNull()
    val state = info.exposureState
    val physicalRange = chars?.get(C.CONTROL_AE_COMPENSATION_RANGE)
    val physicalStep = chars?.get(C.CONTROL_AE_COMPENSATION_STEP)
    val supported = state.isExposureCompensationSupported && (physical == null ||
        (physicalStep == state.exposureCompensationStep && physicalRange != null && physicalRange.contains(0)))
    val range = if (supported) {
        val reported = state.exposureCompensationRange
        maxOf(reported.lower,physicalRange?.lower ?: reported.lower)..minOf(reported.upper,physicalRange?.upper ?: reported.upper)
    } else 0..0
    val step = if (supported) state.exposureCompensationStep.toFloat() else 0f
    val center = SurfaceOrientedMeteringPointFactory(1f,1f).createPoint(.5f,.5f)
    fun region(flag: Int) = runCatching {
        info.isFocusMeteringSupported(FocusMeteringAction.Builder(center,flag).build())
    }.getOrDefault(false)
    val af = region(FocusMeteringAction.FLAG_AF) && chars?.get(C.CONTROL_MAX_REGIONS_AF) != 0 && chars?.get(C.LENS_INFO_MINIMUM_FOCUS_DISTANCE) != 0f &&
        chars?.get(C.CONTROL_AF_AVAILABLE_MODES)?.contains(R.CONTROL_AF_MODE_AUTO) != false
    val ae = region(FocusMeteringAction.FLAG_AE) && chars?.get(C.CONTROL_MAX_REGIONS_AE) != 0
    val canLock = interop != null && chars?.get(C.CONTROL_AE_LOCK_AVAILABLE) == true
    val handler = Handler(Looper.getMainLooper())
    var active = true
    var generation = 0L
    var evRequest = 0L
    var acceptedEv = state.exposureCompensationIndex
    var evTimeout: Runnable? = null
    var requestedAe = false
    var ongoing = false
    var watchdog: Runnable? = null
    fun setLock(on: Boolean, failed: () -> Unit) {
        val id = generation
        requestedAe = on
        try {
            val options = CaptureRequestOptions.Builder().setCaptureRequestOption(R.CONTROL_AE_LOCK,on).build()
            val source = checkNotNull(interop)
            // Avoid a permanent AE_LOCK=false override during CameraX still/flash capture.
            val future = if (!on && pro.values == SensorValues()) source.clearCaptureRequestOptions()
                else source.addCaptureRequestOptions(options)
            future.addListener({
                if (active && generation == id && requestedAe == on && runCatching { future.get() }.isFailure)
                    failed()
            },main)
        } catch (_: Exception) { failed() }
    }
    fun cancel() {
        generation++
        feed.observe = null
        watchdog?.let(handler::removeCallbacks)
        watchdog = null
        if (ongoing) runCatching { control.cancelFocusAndMetering() }
        ongoing = false
        if (requestedAe) setLock(false) { lockWarning("曝光解锁未确认，请切换镜头重试") }
    }
    fun meter(x: Float,y: Float): Boolean {
        val mark = focusMark ?: return false
        val id = ++generation
        val useAf = af && pro.values.focus == null
        val useAe = ae && pro.values.iso == null
        val wantAe = mark.hold && canLock && pro.values.iso == null && flash == FlashChoice.OFF
        val flags = (if (useAf) FocusMeteringAction.FLAG_AF else 0) or
            (if (useAe) FocusMeteringAction.FLAG_AE else 0)
        var done = flags == 0
        var focused = false
        var aeAttempted = false
        var latest = LockState()
        var lastFrame = SystemClock.elapsedRealtime()
        val start = lastFrame
        if (flags != 0) {
            if (view.width <= 0 || view.height <= 0) return false
            // PreviewView handles sensor rotation, scale type and the front camera mirror.
            val point = view.meteringPointFactory.createPoint(x*view.width,y*view.height)
            val builder = FocusMeteringAction.Builder(point,flags)
            if (mark.hold) builder.disableAutoCancel()
            else builder.setAutoCancelDuration(4,java.util.concurrent.TimeUnit.SECONDS)
            val action = builder.build()
            if (!info.isFocusMeteringSupported(action)) return false
            val future = control.startFocusAndMetering(action)
            ongoing = true
            future.addListener({
                if (id != generation) return@addListener
                val result = runCatching { future.get() }.getOrNull()
                done = true
                focused = useAf && result?.isFocusSuccessful == true
                if (result == null || !mark.hold) {
                    focusSettled(mark,if (useAf) focused else result != null)
                    if (result == null) cancel()
                }
            },main)
        }
        if (!mark.hold) {
            if (flags == 0) focusSettled(mark,false)
            return true
        }
        var next = 0L
        feed.observe = observe@{ result ->
            val now = SystemClock.elapsedRealtime()
            if (now < next) return@observe
            next = now+100
            @Suppress("DEPRECATION")
            val frame = if (physical == null) result else result.physicalCameraResults[physical] ?: return@observe
            val a = frame[F.CONTROL_AF_STATE]
            val e = frame[F.CONTROL_AE_STATE]
            val l = frame[F.CONTROL_AE_LOCK]
            main.execute {
                if (generation != id) return@execute
                lastFrame = now
                if (!done) return@execute
                if (wantAe && !aeAttempted && (e == F.CONTROL_AE_STATE_CONVERGED ||
                    e == F.CONTROL_AE_STATE_FLASH_REQUIRED)) {
                    aeAttempted = true
                    setLock(true) { lockWarning("镜头未确认曝光锁定") }
                    return@execute
                }
                val actual = confirmedLocks(focused,wantAe && requestedAe,a,e,l)
                latest = actual
                if (focusing && (!useAf || !focused || actual.af) && (!wantAe || actual.ae)) {
                    if (!actual.any) cancel()
                    settleLock(mark,actual)
                } else if (!focusing && locks.any && locks != actual) {
                    val kept = LockState(locks.af && actual.af,locks.ae && actual.ae)
                    if (!kept.ae && requestedAe) setLock(false) { lockWarning("曝光解锁未确认") }
                    if (!kept.any) cancel()
                    lostLock(kept)
                }
            }
        }
        val check = object : Runnable {
            override fun run() {
                if (generation != id) return
                val now = SystemClock.elapsedRealtime()
                if (now-lastFrame > 2000 || (focusing && now-start >= 5000 && !latest.any)) {
                    cancel()
                    if (focusing) settleLock(mark,LockState()) else lostLock(LockState())
                    return
                }
                if (focusing && now-start >= 5000) {
                    // Preserve a confirmed AF lock when the AE request was ignored, and vice versa.
                    aeAttempted = true
                    if (!latest.ae && requestedAe) setLock(false) { lockWarning("曝光解锁未确认") }
                    settleLock(mark,latest)
                }
                handler.postDelayed(this,500)
            }
        }
        watchdog = check
        handler.postDelayed(check,500)
        return true
    }
    val detach = attach(
        RigLimits(capture != null && info.hasFlashUnit(),range,step,af,ae,canLock),
        lensId = lensId, flash = { capture?.flashMode = it }, torch = { control.enableTorch(it) },
        ev = { requested ->
            if (supported) {
                val ticket = ++evRequest
                evTimeout?.let(handler::removeCallbacks)
                evPending = true
                fun finish(success: Boolean) {
                    if (ticket != evRequest || !active) return
                    evTimeout?.let(handler::removeCallbacks)
                    evPending = false
                    if (success) acceptedEv = requested else evFailed(requested,acceptedEv)
                }
                val timeout = Runnable {
                    if (active && ticket == evRequest && evPending)
                        lockWarning("曝光补偿仍待镜头确认")
                }
                evTimeout = timeout
                handler.postDelayed(timeout,2500)
                try {
                    val result = control.setExposureCompensationIndex(requested)
                    result.addListener({
                        finish(runCatching { result.get() }.getOrNull() == requested)
                    },main)
                } catch (_: Exception) { finish(false) }
            }
        }, focus = ::meter, cancel = ::cancel
    )
    return { active = false; evRequest++; evTimeout?.let(handler::removeCallbacks); detach() }
}
