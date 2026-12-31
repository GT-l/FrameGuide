package com.frameguide

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

/** 两个回调均在主线程串行处理。先到的结果不可覆盖，只有一个出口。 */
internal class MotionPair {
    enum class Result { STILL, MOTION, FAILED }
    private var still: Boolean? = null
    private var clip: Boolean? = null
    private var done = false

    fun photo(ok: Boolean): Result? {
        if (still == null) still = ok
        return settle()
    }
    fun video(ok: Boolean): Result? {
        if (clip == null) clip = ok
        return settle()
    }
    private fun settle(): Result? {
        if (done || still == null || (still == true && clip == null)) return null
        done = true
        return when {
            still == false -> Result.FAILED
            clip == true -> Result.MOTION
            else -> Result.STILL
        }
    }
}

internal fun shutterUs(encodedUs: Long, elapsedMs: Long, durationUs: Long): Long =
    (encodedUs + elapsedMs.coerceAtLeast(0) * 1000).coerceIn(0, (durationUs - 33_334).coerceAtLeast(0))

/**
 * 仅在用户开启实况、相机前台打开时预录短片。一个在写片段，轮换时不延迟快门。
 * 授予麦克风时每段同时录下环境声；未授权或录音失败仍保留画面。
 * 每段独立持有照片回调，旧段结束、重新绑定甚至退出界面都不会取消照片保存。
 */
internal data class LiveMedia(val motion: File?, val video: File) {
    fun delete() {
        motion?.delete()
        video.delete()
    }
}

/** Transfer ownership only after building the file. A failed container still leaves a valid JPEG. */
internal fun settleLive(
    clip: File, directory: File, valid: (File) -> Boolean,
    build: (File) -> Boolean, publish: (LiveMedia?) -> Unit
) {
    var dest: File? = null
    var result: LiveMedia? = null
    try {
        if (valid(clip)) {
            result = LiveMedia(null, clip)
            val output = File.createTempFile("motion-", ".jpg", directory)
            dest = output
            if (build(output)) result = LiveMedia(output, clip)
        }
    } catch (failure: Throwable) {
        failure.checkRecoverable()
    } finally {
        if (result?.motion == null) dest?.delete()
        if (result == null) clip.delete()
        publish(result)
    }
}

internal class LiveBuffer(
    private val app: Context,
    private val recorder: Recorder,
    private val launchSegment: (Segment) -> Unit = { it.start() },
    private val audio: Boolean = false,
    private val status: (String) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private var current: Segment? = null
    private var running = false
    private var recent: Segment? = null
    private var silentRetry = false
    private var retried = false
    private val retry = Runnable { if (running && current == null) begin() }
    private val expire = Runnable { discardRecent() }

    private fun discardRecent() {
        handler.removeCallbacks(expire)
        recent?.clip?.delete()
        recent = null
    }

    private fun recover() {
        if (!running) return
        if (retried) status("实况不可用，拍摄静态照片")
        else {
            silentRetry = audio
            retried = true
            status("正在恢复实况…")
            handler.postDelayed(retry, 500)
        }
    }

    fun setRunning(value: Boolean) {
        if (value == running) return
        running = value
        handler.removeCallbacks(retry)
        if (value) {
            silentRetry = false
            retried = false
            if (current == null) begin()
        } else {
            discardRecent()
            current?.detach()
        }
    }

    private fun begin() {
        if (!running || current != null) return
        status("实况准备中")
        try {
            val segment = Segment(File.createTempFile("live-", ".mp4", app.cacheDir))
            current = segment
            launchSegment(segment)
        } catch (_: Exception) {
            current?.clip?.delete()
            current = null
            recover()
        }
    }

    fun claim(still: File, publish: (LiveMedia?) -> Unit, fail: () -> Unit, profile: MotionProfile): Segment? {
        if (!running) return null
        val active = current
        // Prefer a segment containing the shutter. Only bridge a short encoder rollover gap.
        if (active != null && active.readyForShot() && active.claim(still,publish,fail,profile)) return active
        val saved = recent
        if (saved != null && saved.freshEnd() && saved.claim(still,publish,fail,profile)) {
            recent = null
            handler.removeCallbacks(expire)
            return saved
        }
        // A first keyframe can arrive between the press and JPEG completion. Do not delay the JPEG.
        if (active != null && active.claim(still,publish,fail,profile)) return active
        android.util.Log.i("FrameGuideLive","static: no eligible segment")
        return null
    }

    inner class Segment(val clip: File) {
        private var recording: Recording? = null
        private var started = false
        private var stopping = false
        private var finalized = false
        private var detached = false
        private var stopMs: Long? = null
        private var pressedMs: Long? = null
        private var mediaUs = 0L
        private var sampleMs = 0L
        private var profile: MotionProfile = GoogleMotion
        private var pts = -1L
        private var durationUs = 0L
        private val pair = MotionPair()
        private var still: File? = null
        private lateinit var publish: (LiveMedia?) -> Unit
        private lateinit var fail: () -> Unit
        private val stopTimer = Runnable { stop() }
        private val timeout = Runnable { finish(false, 0L) }
        private val stale = Runnable {
            if (running && !detached && !finalized && !stopping && still == null) {
                status("实况准备中")
                stop()
            }
        }

        fun start() {
            val options = FileOutputOptions.Builder(clip)
                .setDurationLimitMillis(6000).setFileSizeLimit(16L * 1024 * 1024).build()
            val pending = recorder.prepareRecording(app, options)
            // 麦克风被占用或权限在绑定后被收回时只静音本段，不让实况整体失败。
            val withSound = if (audio && !silentRetry && app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED) {
                try { pending.withAudioEnabled(); true }
                catch (_: SecurityException) { false }
                catch (_: IllegalStateException) { false }
            } else false
            recording = pending.start(app.mainExecutor) events@{ event ->
                if (finalized) return@events
                val us = event.recordingStats.recordedDurationNanos / 1000
                when (event) {
                    is VideoRecordEvent.Start -> started = true
                    is VideoRecordEvent.Status -> {
                        val active = withSound && event.recordingStats.audioStats.audioState ==
                            androidx.camera.video.AudioStats.AUDIO_STATE_ACTIVE
                        progress(us,active)
                    }
                    is VideoRecordEvent.Finalize -> finish(!event.hasError() ||
                        event.error == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED ||
                        event.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED, us)
                    else -> Unit
                }
            }
            handler.postDelayed(stopTimer, 3000)
        }

        private var lastAudio: Boolean? = null
        fun progress(us: Long, active: Boolean = false) {
            if (!started || finalized || stopping || us <= mediaUs) return
            handler.removeCallbacks(stale)
            handler.postDelayed(stale, 750)
            mediaUs = us
            sampleMs = SystemClock.elapsedRealtime()
            pressedMs?.let { if (pts < 0L) pts = (us - (sampleMs-it)*1000).coerceAtLeast(0L) }
            if (running && readyForShot() && recent != null) discardRecent()
            if (running && readyForShot() && still == null && lastAudio != active) {
                lastAudio = active
                status(if (active) "实况已就绪 · 有声" else "实况已就绪 · 静音")
            }
        }

        fun readyForShot() = started && mediaUs >= 250_000 && !stopping && !finalized && !detached &&
            SystemClock.elapsedRealtime() - sampleMs in 0..750

        // A stop watchdog must not make a stalled encoder look fresh again.
        fun freshEnd(): Boolean {
            val now = SystemClock.elapsedRealtime()
            return stopMs?.let { now-it in 0..750 } == true &&
                mediaUs > 0 && now-sampleMs in 0..750
        }

        fun detach() {
            detached = true
            stop()
        }

        fun claim(file: File, save: (LiveMedia?) -> Unit, error: () -> Unit, format: MotionProfile = GoogleMotion): Boolean {
            if (detached || still != null) return false
            if (finalized && (recent !== this || !freshEnd())) return false
            if (stopping && !freshEnd()) return false
            if (!finalized && !stopping && mediaUs > 0 && SystemClock.elapsedRealtime()-sampleMs > 750) return false
            profile = format
            still = file
            publish = save
            fail = error
            if (finalized) {
                pts = shutterUs(durationUs,0,durationUs)
                pair.video(true)
            } else {
                status("实况拍摄中")
                shutter()
            }
            return true
        }

        // 先记按键时刻。设备若提供曝光开始事件，用更接近传感器的时刻修正。
        fun shutter() {
            if (finalized) return
            val shutterMs = SystemClock.elapsedRealtime()
            pressedMs = shutterMs
            pts = if (started && mediaUs > 0) shutterUs(mediaUs, shutterMs - sampleMs, Long.MAX_VALUE) else -1L
            if (stopping) return
            handler.removeCallbacks(stopTimer)
            handler.postDelayed(stopTimer, 1100)
        }

        fun photo(ok: Boolean) {
            resolve(pair.photo(ok))
            if (!ok) stop()
        }

        fun stop() {
            if (stopping || finalized) return
            handler.removeCallbacks(stale)
            stopping = true
            stopMs = SystemClock.elapsedRealtime()
            handler.removeCallbacks(stopTimer)
            if (running && still == null) status("实况准备中")
            handler.postDelayed(timeout, 5000)
            runCatching { recording?.stop() }
        }

        fun finish(ok: Boolean, us: Long) {
            if (finalized) return
            handler.removeCallbacks(stale)
            finalized = true
            handler.removeCallbacks(stopTimer)
            handler.removeCallbacks(timeout)
            recording = null
            durationUs = if (us > 0) us else mediaUs
            val usable = ok && durationUs > 33_334
            // Duration/file-size limits can finalize before our rolling stop timer.
            if (usable && stopMs == null) stopMs = sampleMs
            if (current === this) current = null
            if (still != null) {
                if (pts < 0 && usable) pts = if (stopping && mediaUs > 0) durationUs else 0L
                if (!usable) android.util.Log.i("FrameGuideLive","static: finalize ok=$ok durationUs=$durationUs")
                resolve(pair.video(usable))
            } else if (running && !detached && usable && freshEnd()) {
                discardRecent()
                recent = this
                handler.postDelayed(expire, (750 - (SystemClock.elapsedRealtime()-checkNotNull(stopMs))).coerceAtLeast(0))
            } else clip.delete()
            if (!running) return
            if (usable || detached) {
                retried = false
                begin()
            } else recover()
        }

        private fun resolve(result: MotionPair.Result?) {
            when (result) {
                MotionPair.Result.FAILED -> {
                    detached = true
                    still = null
                    if (finalized) clip.delete()
                    fail()
                }
                MotionPair.Result.STILL -> { clip.delete(); publish(null) }
                MotionPair.Result.MOTION -> {
                    val jpeg = checkNotNull(still)
                    val timestamp = if (pts < 0L) -1L else shutterUs(pts, 0, durationUs)
                    try {
                        Dispatchers.IO.asExecutor().execute {
                            settleLive(clip, app.cacheDir, MotionPhoto::isCompleteMp4,
                                build = { dest ->
                                    MotionPhoto.build(jpeg, clip, dest, timestamp, profile)
                                },
                                publish = { media ->
                                    if (media == null) android.util.Log.i("FrameGuideLive","static: incomplete MP4")
                                    publish(media)
                                })
                        }
                    } catch (failure: Throwable) {
                        failure.checkRecoverable()
                        clip.delete()
                        publish(null)
                    }
                }
                null -> Unit
            }
        }
    }
}
