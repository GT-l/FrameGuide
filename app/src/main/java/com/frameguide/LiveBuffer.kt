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
 * 仅在用户开启实况、相机前台打开时预录无声短片。一个在写片段，轮换时不延迟快门。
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
    private val status: (String) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private var current: Segment? = null
    private var running = false

    fun setRunning(value: Boolean) {
        if (value == running) return
        running = value
        if (value && current == null) begin()
        if (!value) current?.stop()
    }

    private fun begin() {
        if (!running) return
        status("实况准备中")
        try {
            val segment = Segment(File.createTempFile("live-", ".mp4", app.cacheDir))
            current = segment
            segment.start()
        } catch (_: Exception) {
            current?.clip?.delete()
            current = null
            status("实况不可用，拍摄静态照片")
        }
    }

    fun claim(still: File, publish: (LiveMedia?) -> Unit, fail: () -> Unit): Segment? =
        current?.takeIf { running && it.claim(still, publish, fail) }

    inner class Segment(val clip: File) {
        private var recording: Recording? = null
        private var started = false
        private var stopping = false
        private var finalized = false
        private var mediaUs = 0L
        private var sampleMs = 0L
        private var pts = -1L
        private var durationUs = 0L
        private val pair = MotionPair()
        private var still: File? = null
        private lateinit var publish: (LiveMedia?) -> Unit
        private lateinit var fail: () -> Unit
        private val stopTimer = Runnable { stop() }
        private val timeout = Runnable { finish(false, 0L) }

        fun start() {
            val options = FileOutputOptions.Builder(clip)
                .setDurationLimitMillis(6000).setFileSizeLimit(16L * 1024 * 1024).build()
            recording = recorder.prepareRecording(app, options).start(app.mainExecutor) events@{ event ->
                if (finalized) return@events
                val us = event.recordingStats.recordedDurationNanos / 1000
                when (event) {
                    is VideoRecordEvent.Start -> started = true
                    is VideoRecordEvent.Status -> if (started && !stopping && us > mediaUs) {
                        if (mediaUs == 0L && running) status("实况预录中")
                        mediaUs = us
                        sampleMs = SystemClock.elapsedRealtime()
                    }
                    is VideoRecordEvent.Finalize -> finish(!event.hasError() ||
                        event.error == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED ||
                        event.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED, us)
                    else -> Unit
                }
            }
            handler.postDelayed(stopTimer, 3000)
        }

        fun claim(file: File, save: (LiveMedia?) -> Unit, error: () -> Unit): Boolean {
            if (!started || mediaUs <= 0 || stopping || finalized || still != null) return false
            still = file
            publish = save
            fail = error
            status("实况拍摄中")
            shutter()
            return true
        }

        // 先记按键时刻。设备若提供曝光开始事件，用更接近传感器的时刻修正。
        fun shutter() {
            if (stopping || finalized) return
            val shutterMs = SystemClock.elapsedRealtime()
            // 已有编码进度才领取预录片段，准备期间按下快门直接保存静态照片。
            pts = if (started && mediaUs > 0) shutterUs(mediaUs, shutterMs - sampleMs, Long.MAX_VALUE) else -1L
            handler.removeCallbacks(stopTimer)
            handler.postDelayed(stopTimer, 1100)
        }

        fun photo(ok: Boolean) {
            resolve(pair.photo(ok))
            if (!ok) stop()
        }

        fun stop() {
            if (stopping || finalized) return
            stopping = true
            handler.removeCallbacks(stopTimer)
            if (running && still == null) status("实况准备中")
            handler.postDelayed(timeout, 5000)
            runCatching { recording?.stop() }
        }

        private fun finish(ok: Boolean, us: Long) {
            if (finalized) return
            finalized = true
            handler.removeCallbacks(stopTimer)
            handler.removeCallbacks(timeout)
            recording = null
            durationUs = us
            current = null
            if (still == null) clip.delete() else resolve(pair.video(ok && us > 33_334))
            if (!running) return
            // 编码器故障时避免无限重试。
            if (ok && us > 0) begin() else status("实况不可用，拍摄静态照片")
        }

        private fun resolve(result: MotionPair.Result?) {
            when (result) {
                MotionPair.Result.FAILED -> {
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
                                build = { dest -> MotionPhoto.build(jpeg, clip, dest, timestamp) },
                                publish = publish)
                        }
                    } catch (failure: Throwable) {
                        failure.checkRecoverable()
                        clip.delete()
                        fail()
                    }
                }
                null -> Unit
            }
        }
    }
}
