package com.frameguide

import android.app.KeyguardManager
import android.content.ContentValues
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Range
import android.widget.Toast
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.video.VideoCapture
import androidx.camera.view.PreviewView
import androidx.compose.runtime.*
import androidx.core.view.doOnLayout
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlin.math.roundToInt

internal enum class ClipPhase { IDLE, STARTING, RECORDING, FINISHING }

/** 停录后等待 Finalize，忽略迟到的 Start 和 Status。超时会关闭整个会话。 */
internal class ClipState {
    var phase by mutableStateOf(ClipPhase.IDLE)
        private set
    var seconds by mutableLongStateOf(0L)
        private set
    val busy get() = phase != ClipPhase.IDLE
    fun begin(): Boolean {
        if (busy) return false
        seconds = 0
        phase = ClipPhase.STARTING
        return true
    }
    fun started() {
        if (phase == ClipPhase.STARTING) phase = ClipPhase.RECORDING
    }
    fun tick(ns: Long) {
        if (phase == ClipPhase.RECORDING) seconds = maxOf(seconds,ns/1_000_000_000)
    }
    fun stop(): Boolean {
        if (!busy || phase == ClipPhase.FINISHING) return false
        phase = ClipPhase.FINISHING
        return true
    }
    fun finish() { phase = ClipPhase.IDLE }
}

internal enum class ClipQuality(val label: String, val quality: Quality) {
    HD("720p", Quality.HD), FHD("1080p", Quality.FHD), UHD("4K", Quality.UHD)
}

/** 录像规格。画质、帧率或防抖不受支持时回退到默认值。 */
internal data class ClipSpec(
    val quality: ClipQuality = ClipQuality.FHD,
    val fps: Int = 30,
    val stabilization: Boolean = false,
    val audio: Boolean = false
) {
    val label: String get() = buildString {
        append(quality.label).append(" · ").append(fps).append("fps")
        if (stabilization) append(" · 防抖")
        append(if (audio) " · 有声" else " · 静音")
    }
}

internal fun videoValues(now: Long) = ContentValues().apply {
    put(MediaStore.Video.Media.DISPLAY_NAME,"FrameGuide_$now.mp4")
    put(MediaStore.Video.Media.MIME_TYPE,"video/mp4")
    put(MediaStore.Video.Media.RELATIVE_PATH,"Movies/FrameGuide")
}

internal fun videoResult(error: Int, hasFile: Boolean): String = when {
    error == VideoRecordEvent.Finalize.ERROR_NONE && hasFile -> "视频已保存至 Movies/FrameGuide"
    error == VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE -> "存储空间不足，请清理后重试"
    error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA -> "录制时间太短，请重试"
    error == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE -> "相机中断，请检查相册"
    else -> "视频保存失败，请检查相册和存储空间"
}

/**
 * 视频使用独立绑定，不占用拍照和姿态分析的输出流。
 * 转屏只更新目标方向，不重建会话，因此录制不会因转屏中断。
 */
internal class VideoSession(
    private val owner: LifecycleOwner,
    private val view: PreviewView,
    private val front: Boolean,
    grade: Grade?,
    private val zoom: CameraZoom,
    private val spec: ClipSpec,
    private val audioGranted: Boolean,
    private val message: (String) -> Unit
) {
    private var detachZoom: (() -> Unit)? = null
    private val app = view.context.applicationContext
    private val main = app.mainExecutor
    private val handler = Handler(Looper.getMainLooper())
    private var preview: Preview? = null
    private var recorder: Recorder? = null
    private var capture: VideoCapture<Recorder>? = null
    private val effect = grade?.let {
        LutPreview(it,video = true) { main.execute { fail("调色视频不可用，请切换原色重试") } }
    }
    private var provider: ProcessCameraProvider? = null
    private var cameraState: LiveData<CameraState>? = null
    private var active: Recording? = null
    private var closed = false
    /** 实际生效的规格。档位达不到请求帧率时会降帧率，界面按这个显示。 */
    var effective by mutableStateOf(spec)
        private set
    private var streaming by mutableStateOf(false)
    private var open by mutableStateOf(false)
    val clip = ClipState()
    var error by mutableStateOf("")
        private set
    val ready get() = streaming && open && error.isEmpty() && !closed
    private val timeout = Runnable { if (!ready) fail("视频连接超时，请重试或切换原色") }
    private val startTimeout = Runnable {
        if (clip.phase == ClipPhase.STARTING) fail("录像启动超时，请重试")
    }
    private val finalizeTimeout = Runnable {
        // 只释放本次的操作锁。迟到的 Finalize 仍然按真实结果提示保存状态。
        if (clip.phase == ClipPhase.FINISHING) {
            clip.finish()
            if (!closed) fail("保存耗时较长，请稍后查看相册")
        }
    }
    private val stream = Observer<PreviewView.StreamState> {
        streaming = it == PreviewView.StreamState.STREAMING
        if (ready) handler.removeCallbacks(timeout)
    }
    private val camera = Observer<CameraState> {
        open = it.type == CameraState.Type.OPEN && it.error == null
        if (it.error != null) fail("相机暂不可用，请关闭其他相机应用后重试")
        if (ready) handler.removeCallbacks(timeout)
    }
    private fun fail(reason: String) {
        if (closed) return
        error = reason
        close()
    }

    private fun build(s: ClipSpec) {
        val rate = Range(s.fps,s.fps)
        preview = Preview.Builder().setTargetFrameRate(rate)
            .setPreviewStabilizationEnabled(s.stabilization).build()
        val rec = Recorder.Builder()
            .setQualitySelector(QualitySelector.from(s.quality.quality,
                FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)))
            .setAspectRatio(AspectRatio.RATIO_16_9).build()
        recorder = rec
        capture = VideoCapture.Builder(rec).setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
            .setTargetFrameRate(rate).setVideoStabilizationEnabled(s.stabilization).build()
    }

    /**
     * 按镜头实际能力落规格：请求的画质不支持就退到下一档，档位达不到请求帧率就降帧率。
     * 界面与录制都按返回的规格走，避免出现「显示 4K 60fps、实际录不出来」。
     */
    private fun supported(source: ProcessCameraProvider, selector: CameraSelector, s: ClipSpec): ClipSpec {
        val info = runCatching { source.getCameraInfo(selector) }.getOrNull() ?: return s
        val caps = runCatching { Recorder.getVideoCapabilities(info) }.getOrNull() ?: return s
        val order = listOf(ClipQuality.UHD, ClipQuality.FHD, ClipQuality.HD)
        for (quality in order.drop(order.indexOf(s.quality).coerceAtLeast(0))) {
            if (!runCatching { caps.isQualitySupported(quality.quality, DynamicRange.SDR) }.getOrDefault(false)) continue
            // 同一档位可以有多个帧率配置，取最高帧率而不是默认那一档，否则 4K 60fps 会被误判成 30fps。
            val rates = runCatching {
                caps.getProfiles(quality.quality, DynamicRange.SDR)?.videoProfiles?.map { it.frameRate }
            }.getOrNull().orEmpty()
            val rate = rates.maxOrNull() ?: 0
            val fps = when {
                rate <= 0 || rate >= s.fps -> s.fps
                rate >= 30 -> 30
                else -> rate
            }
            return s.copy(quality = quality, fps = fps)
        }
        return s
    }

    private fun attach(source: ProcessCameraProvider, s: ClipSpec) {
        provider = source
        val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        check(source.hasCamera(selector)) { "no camera" }
        val real = supported(source, selector, s)
        if (real != s) message("当前镜头不支持 " + s.quality.label + " " + s.fps + "fps，已改用 "
            + real.quality.label + " " + real.fps + "fps")
        effective = real
        build(real)
        val p = checkNotNull(preview)
        val c = checkNotNull(capture)
        val rotation = view.display.rotation
        p.targetRotation = rotation
        c.targetRotation = rotation
        p.setSurfaceProvider(view.surfaceProvider)
        // 不使用视图视口：画幅由用例自身决定，转屏时无需重新绑定。
        val group = UseCaseGroup.Builder()
            .addUseCase(p).addUseCase(c)
            .apply { effect?.let { addEffect(it.effect) } }.build()
        val bound = source.bindToLifecycle(owner,selector,group)
        detachZoom = zoom.bind(bound,main)
        cameraState = bound.cameraInfo.cameraState
        view.previewStreamState.observe(owner,stream)
        cameraState?.observe(owner,camera)
    }

    fun bind() {
        handler.postDelayed(timeout,12_000)
        val future = try { ProcessCameraProvider.getInstance(app) }
        catch (_: Exception) { fail("无法连接相机，请重试"); return }
        future.addListener({
            if (!closed) view.doOnLayout {
                if (closed) return@doOnLayout
                val source = runCatching { future.get() }.getOrNull()
                if (source == null) { fail("无法连接相机，请重试"); return@doOnLayout }
                if (runCatching { attach(source,spec) }.isSuccess) return@doOnLayout
                runCatching {
                    detachZoom?.invoke()
                    detachZoom = null
                    source.unbindAll()
                }
                val fallback = ClipSpec()
                if (spec != fallback && runCatching { attach(source,fallback) }.isSuccess) {
                    message("当前镜头不支持该规格，已改用 1080p 30fps" + if (spec.audio) "，声音已关闭" else "")
                } else {
                    fail(if (effect == null) "此镜头暂不支持录像，请换镜头重试"
                        else "此镜头无法绑定调色，请切换原色重试")
                }
            }
        },main)
    }

    /** 转屏时只更新方向，录制中的片段继续。 */
    fun setRotation(rotation: Int) {
        preview?.targetRotation = rotation
        capture?.targetRotation = rotation
    }

    /** 录完回读实际输出：界面规格与文件不一致时纠正并提示。 */
    private fun verify(uri: Uri) {
        Dispatchers.IO.asExecutor().execute io@{
            val actual = runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(app, uri)
                    val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    val fps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toDoubleOrNull()
                    val audio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                    Triple(minOf(width, height), fps, audio == "yes")
                } finally { retriever.release() }
            }.getOrNull() ?: return@io
            main.execute ui@{
                if (closed) return@ui
                val (short, fps, hasAudio) = actual
                val quality = when {
                    short >= 2000 -> ClipQuality.UHD
                    short >= 1000 -> ClipQuality.FHD
                    else -> ClipQuality.HD
                }
                val rate = fps?.roundToInt()?.takeIf { it > 0 } ?: effective.fps
                val silent = effective.audio && audioGranted && !hasAudio
                if (quality == effective.quality && rate == effective.fps && !silent) return@ui
                effective = effective.copy(quality = quality, fps = rate,
                    audio = if (silent) false else effective.audio)
                message("实际输出为 ${quality.label} ${rate}fps" + if (silent) "，未录到声音" else "")
            }
        }
    }

    fun start() {
        val rec = recorder
        if (!ready || rec == null || !app.getSystemService(PowerManager::class.java).isInteractive ||
            app.getSystemService(KeyguardManager::class.java).isKeyguardLocked || !clip.begin()) return
        try {
            val output = MediaStoreOutputOptions.Builder(app.contentResolver,MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                .setContentValues(videoValues(System.currentTimeMillis())).build()
            handler.postDelayed(startTimeout,10_000)
            val pending = rec.prepareRecording(app,output)
            // 按实际生效的规格录音，回退后声音状态与录制保持一致。
            if (effective.audio && audioGranted) pending.withAudioEnabled()
            active = pending.start(main) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> {
                        handler.removeCallbacks(startTimeout)
                        clip.started()
                    }
                    is VideoRecordEvent.Status -> clip.tick(event.recordingStats.recordedDurationNanos)
                    is VideoRecordEvent.Finalize -> {
                        handler.removeCallbacks(startTimeout)
                        handler.removeCallbacks(finalizeTimeout)
                        active = null
                        clip.finish()
                        val uri = event.outputResults.outputUri
                        if (uri != Uri.EMPTY && event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA) {
                            Dispatchers.IO.asExecutor().execute { runCatching { app.contentResolver.delete(uri,null,null) } }
                        }
                        if (uri != Uri.EMPTY && event.error == VideoRecordEvent.Finalize.ERROR_NONE) verify(uri)
                        Toast.makeText(app,videoResult(event.error,uri != Uri.EMPTY),Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } catch (_: Exception) {
            clip.finish()
            fail("录像启动失败，请检查相机和存储空间")
        }
    }

    fun stop() {
        if (!clip.stop()) return
        handler.removeCallbacks(startTimeout)
        handler.postDelayed(finalizeTimeout,15_000)
        active?.stop()
    }

    fun close() {
        if (closed) return
        closed = true
        stop()
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(startTimeout)
        view.previewStreamState.removeObserver(stream)
        detachZoom?.invoke()
        detachZoom = null
        cameraState?.removeObserver(camera)
        val p = preview
        val c = capture
        if (p != null && c != null) provider?.unbind(p,c)
        effect?.close()
    }
}
