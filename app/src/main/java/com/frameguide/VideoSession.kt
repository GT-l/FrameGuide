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
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.video.VideoCapture
import androidx.camera.view.PreviewView
import androidx.compose.runtime.*
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import java.util.Locale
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

/** 录像规格。画质、帧率或防抖不受支持时回退到默认值。boost 是相对常规码率的倍数。 */
internal data class ClipSpec(
    val quality: ClipQuality = ClipQuality.FHD,
    val fps: Int = 30,
    val stabilization: Boolean = false,
    val audio: Boolean = false,
    val boost: Float = 1f
) {
    val label: String get() = buildString {
        append(quality.label).append(" · ").append(fps).append("fps")
        if (stabilization) append(" · 防抖")
        append(if (audio) " · 有声" else " · 静音")
        when { boost >= 2.2f -> append(" · 极高码率"); boost > 1f -> append(" · 高码率") }
    }
}

/** 按分辨率档位估算常规目标码率；编码器会把请求当作上限建议。 */
internal fun ClipSpec.targetBitrate(): Int {
    val base = when (quality) {
        ClipQuality.HD -> 12_000_000f
        ClipQuality.FHD -> 24_000_000f
        ClipQuality.UHD -> 55_000_000f
    }
    return (base * boost).roundToInt()
}

internal fun ClipSpec.attempts(mic: Boolean): List<ClipSpec> {
    val first = copy(audio = audio && mic)
    return buildList {
        for (level in ClipQuality.entries.reversed().dropWhile { it != first.quality }) {
            // Keep resolution first. At each frame rate try the requested stabilization, then disable it.
            for (rate in listOf(first.fps,60,30).distinct().filter { it <= first.fps }) {
                val candidate = first.copy(quality = level, fps = rate)
                add(candidate)
                if (candidate.stabilization) add(candidate.copy(stabilization = false))
            }
        }
    }
}

internal fun ClipSpec.rateIssue(query: () -> Set<Range<Int>>): String? {
    if (fps <= 30) return null
    val ranges = try { query() } catch (_: Exception) { return "会话帧率查询失败" }
    return when {
        ranges.isEmpty() -> "会话未报告帧率"
        ranges.none { it.contains(fps) } -> "会话只报告 " + ranges.joinToString { "${it.lower}–${it.upper}" }
        else -> null
    }
}

internal fun ClipSpec.acceptsSessionRates(query: () -> Set<Range<Int>>) = rateIssue(query) == null

internal fun measuredRate(frames: Long?, millis: Long?): String {
    if (frames == null || frames < 2 || millis == null || millis <= 0) return "帧率未知"
    return String.format(Locale.ROOT, "%.1ffps", frames * 1000.0 / millis)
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
    error == VideoRecordEvent.Finalize.ERROR_ENCODING_FAILED -> "编码失败，请降低规格或关闭滤镜后重试"
    error == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE -> "相机中断，请检查相册"
    else -> "视频保存失败，请检查相册和存储空间"
}

internal fun verifiedResult(error: Int, readable: Boolean): String = when {
    !readable && error == VideoRecordEvent.Finalize.ERROR_NONE -> "无法确认视频是否可读取，请检查相册"
    !readable || error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA -> videoResult(error,false)
    error == VideoRecordEvent.Finalize.ERROR_NONE -> videoResult(error,true)
    error == VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE -> "空间不足，已保留部分视频，请检查回放"
    else -> "录像中断，已保留部分视频，请检查回放"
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
    private var spec: ClipSpec,
    private val audioGranted: Boolean,
    private val filters: FilterFrames?,
    private val lensKey: String,
    private val history: VideoHistory,
    private val captures: CaptureJournal,
    private val message: (String) -> Unit
) {
    val rig = CameraRig(message = message)
    private var detachMeter: (() -> Unit)? = null
    private var meterFeed = MeterFeed()
    private var detachZoom: (() -> Unit)? = null
    private val app = view.context.applicationContext
    private val main = app.mainExecutor
    private val handler = Handler(Looper.getMainLooper())
    private var preview: Preview? = null
    private var recorder: Recorder? = null
    private var capture: VideoCapture<Recorder>? = null
    private val effect = grade?.let {
        LutPreview(it,video = true, filters = filters, front = front) { main.execute { fail("调色视频不可用，请切换原色重试") } }
    }
    private var provider: ProcessCameraProvider? = null
    private var cameraState: LiveData<CameraState>? = null
    private var active: Recording? = null
    private var closed = false
    /** 本次绑定使用的目标规格，文件实测结果由 verify 单独回填。 */
    var effective by mutableStateOf(spec)
        private set
    private var qualityKnown by mutableStateOf<Boolean?>(null)
    val selection get() = when (qualityKnown) {
        null -> ""
        false -> "目标 ${effective.label}（画质待确认）"
        true -> "已选目标 " + effective.label
    }
    var sessionRates by mutableStateOf("")
        private set
    var attempts by mutableStateOf("")
        private set
    var lenses by mutableStateOf(listOf(LensOption("","默认")))
        private set
    var lens by mutableStateOf<VideoLens?>(null)
        private set
    var audioWarning by mutableStateOf(false)
        private set
    private var ticket = 0L
    private var sequence = 0L
    private var streaming by mutableStateOf(false)
    private var open by mutableStateOf(false)
    val clip = ClipState()
    var error by mutableStateOf("")
        private set
    val ready get() = streaming && open && error.isEmpty() && !closed
    private val binding = PreviewBinding(view,owner)
    private val timeout = Runnable { if (!ready) fail("视频连接超时，请重试或切换原色") }
    private val startTimeout = Runnable {
        if (clip.phase == ClipPhase.STARTING) fail("录像启动超时，请重试")
    }
    private val finalizeTimeout = Runnable {
        // 只释放本次的操作锁。迟到的 Finalize 仍然按真实结果提示保存状态。
        if (clip.phase == ClipPhase.FINISHING) {
            clip.finish()
            captures.finish(ticket)
            history.update(sequence,"等待保存超时，请检查相册")
            runCatching { active?.close() }
            active = null
            if (!closed) fail("保存耗时较长，请稍后查看相册")
        }
    }
    private val stream = Observer<PreviewView.StreamState> {
        val wasReady = ready
        streaming = it == PreviewView.StreamState.STREAMING
        if (ready) handler.removeCallbacks(timeout)
        else if (wasReady && !closed && !clip.busy) handler.postDelayed(timeout,12_000)
    }
    private val camera = Observer<CameraState> {
        val wasReady = ready
        open = it.type == CameraState.Type.OPEN && it.error == null
        if (it.error != null) fail("相机暂不可用，请关闭其他相机应用后重试")
        if (ready) handler.removeCallbacks(timeout)
        else if (wasReady && !closed && !clip.busy) handler.postDelayed(timeout,12_000)
    }
    private fun fail(reason: String) {
        if (closed) return
        error = reason
        close()
    }

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun build(s: ClipSpec) {
        val physical = lens?.physical
        val rate = Range(s.fps,s.fps)
        val feed = MeterFeed()
        meterFeed = feed
        preview = Preview.Builder().apply {
            Camera2Interop.Extender(this).setSessionCaptureCallback(
                object : android.hardware.camera2.CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(session: android.hardware.camera2.CameraCaptureSession,
                        request: android.hardware.camera2.CaptureRequest, result: android.hardware.camera2.TotalCaptureResult) {
                        feed.observe?.invoke(result)
                    }
                })
        }.setTargetFrameRate(rate)
            .setPreviewStabilizationEnabled(s.stabilization)
            .apply { if (physical != null) Camera2Interop.Extender(this).setPhysicalCameraId(physical) }.build()
        val rec = Recorder.Builder()
            .setQualitySelector(QualitySelector.from(s.quality.quality))
            .apply { if (s.boost > 1f) setTargetVideoEncodingBitRate(s.targetBitrate()) }
            .setAspectRatio(AspectRatio.RATIO_16_9).build()
        recorder = rec
        capture = VideoCapture.Builder(rec).setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
            .setTargetFrameRate(rate).setVideoStabilizationEnabled(s.stabilization)
            .apply { if (physical != null) Camera2Interop.Extender(this).setPhysicalCameraId(physical) }.build()
    }

    @OptIn(ExperimentalSessionConfig::class)
    private fun attach(source: ProcessCameraProvider, selector: CameraSelector, info: CameraInfo, s: ClipSpec): String? {
        val caps = Recorder.getVideoCapabilities(info)
        if (!caps.isQualitySupported(s.quality.quality, DynamicRange.SDR)) return "CameraX 未列出此画质"
        if (s.stabilization && (!caps.isStabilizationSupported ||
            !Preview.getPreviewCapabilities(info).isStabilizationSupported)) return "预览或录像未开放防抖"
        val ranges = runCatching { info.supportedFrameRateRanges }.getOrDefault(emptySet())
        val target = if (s.fps > 30) s else s.copy(fps = minOf(s.fps, ranges.maxOfOrNull { it.upper } ?: s.fps))
        build(target)
        val p = checkNotNull(preview)
        val c = checkNotNull(capture)
        val rotation = view.display.rotation
        p.targetRotation = rotation
        c.targetRotation = rotation
        target.rateIssue {
            val session = SessionConfig(listOf(p, c), effects = listOfNotNull(effect?.effect))
            info.getSupportedFrameRateRanges(session).also { ranges ->
                sessionRates = ranges.joinToString { "${it.lower}–${it.upper}" }
            }
        }?.let { return it }
        p.setSurfaceProvider(view.surfaceProvider)
        // 不使用视图视口：画幅由用例自身决定，转屏时无需重新绑定。
        val group = UseCaseGroup.Builder()
            .addUseCase(p).addUseCase(c)
            .apply { effect?.let { addEffect(it.effect) } }.build()
        val bound = source.bindToLifecycle(owner,selector,group)
        val selected = c.selectedQuality
        val quality = ClipQuality.entries.firstOrNull { it.quality == selected } ?: target.quality
        effective = target.copy(quality = quality)
        qualityKnown = selected == quality.quality
        detachZoom = zoom.bind(bound,main)
        detachMeter = rig.bindTo(bound,null,view,main,lensKey,meterFeed,lens?.physical)
        cameraState = bound.cameraInfo.cameraState
        view.previewStreamState.observe(owner,stream)
        cameraState?.observe(owner,camera)
        if (effective != spec && !closed) message("已调整目标规格 · " + effective.label)
        return null
    }

    fun updateAudio(enabled: Boolean) {
        if (closed || clip.busy || spec.audio == enabled) return
        spec = spec.copy(audio = enabled)
        effective = effective.copy(audio = enabled && hasMic())
    }

    fun updateGrade(grade: Grade) { effect?.grade = grade }

    fun bind() {
        if (closed) return
        effect?.let { filters?.connect(it) }
        handler.postDelayed(timeout,12_000)
        val future = try { ProcessCameraProvider.getInstance(app) }
        catch (_: Exception) { fail("无法连接相机，请重试"); return }
        future.addListener({
            binding.schedule {
                if (closed) return@schedule
                val source = runCatching { future.get() }.getOrNull()
                if (source == null) { fail("无法连接相机，请重试"); return@schedule }
                provider = source
                val base = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                lenses = PhotoCapability.lenses(source,front)
                val defaultId = runCatching { PhotoCapability.cameraId(source.getCameraInfo(base)) }.getOrNull()
                lens = videoLens(defaultId,lenses,lensKey)
                if (lensKey.isNotEmpty() && lens == null) {
                    fail("所选镜头已不可用，请选择默认镜头")
                    return@schedule
                }
                // Select the logical parent. Set physical IDs on both output surfaces in build().
                val selector = if (lensKey.isEmpty()) base else PhotoCapability.selector(base,"L:${lens?.logical}")
                val info = runCatching { source.getCameraInfo(selector) }.getOrNull()
                if (info == null) { fail("无法访问所选镜头"); return@schedule }
                val trace = mutableListOf<String>()
                for (candidate in spec.attempts(hasMic())) {
                    val reason = try { attach(source,selector,info,candidate) }
                        catch (e: Exception) { "配置或绑定失败（${e.javaClass.simpleName}）" }
                    if (closed) return@schedule
                    if (reason == null) {
                        attempts = trace.joinToString("\n")
                        return@schedule
                    }
                    trace += "${candidate.quality.label} · ${candidate.fps}fps" +
                        (if (candidate.stabilization) " · 防抖" else "") + " · $reason"
                    releaseBinding()
                }
                attempts = trace.joinToString("\n")
                fail(if (effect == null) "此镜头暂不支持录像，请换镜头重试"
                    else "此镜头无法绑定调色，请切换原色重试")
            }
        },main)
    }

    /** Update preview immediately, preserve the clip orientation until finalization. */
    fun setRotation(rotation: Int) {
        preview?.targetRotation = rotation
        if (!clip.busy) capture?.targetRotation = rotation
    }

    private fun hasMic() = audioGranted && app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

    // 文件实测值独立于下一次录制配置。缺帧数时不拿请求帧率或慢动作采集帧率代替。
    private fun verify(uri: Uri, id: Long, target: ClipSpec, interrupted: Boolean, details: String,
                       recordingTicket: Long, errorCode: Int) {
        Dispatchers.IO.asExecutor().execute {
            val actual = runCatching {
                val reader = MediaMetadataRetriever()
                try {
                    reader.setDataSource(app, uri)
                    fun number(key: Int) = reader.extractMetadata(key)?.toLongOrNull()
                    val width = checkNotNull(number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
                    val height = checkNotNull(number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
                    check(width > 0 && height > 0 && (number(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: 0) > 0)
                    val rate = measuredRate(number(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT),
                        number(MediaMetadataRetriever.METADATA_KEY_DURATION))
                    val audio = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
                    val track = when {
                        target.audio && !audio -> "缺少音轨"
                        interrupted -> "录音曾中断"
                        audio -> "有音轨"
                        else -> "静音"
                    }
                    val report = checkTracks(app,uri,target.fps,audio)
                    check(report.hasVideoSample)
                    val timing = report.timing
                    val summary = "${width}×${height} · $rate · $track"
                    val bitrate = number(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.takeIf { it > 0 }
                        ?.let { String.format(Locale.ROOT," · 总码率 %.1fMbps",it/1_000_000.0) }.orEmpty()
                    summary to "$summary$bitrate\n$timing"
                } finally { reader.release() }
            }.getOrNull()
            main.execute {
                val outcome = verifiedResult(errorCode,actual != null)
                if (actual != null) captures.publish(recordingTicket,Recent(uri,true))
                history.update(id,"$details\n$outcome\n${actual?.second.orEmpty()}",actual?.first ?: outcome)
                Toast.makeText(app,outcome,Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun start() {
        val rec = recorder
        if (!owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        if (app.checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            fail("相机权限已失效，请重新授权")
            return
        }
        if (captures.busy || !ready || rec == null || !app.getSystemService(PowerManager::class.java).isInteractive ||
            app.getSystemService(KeyguardManager::class.java).isKeyguardLocked || !clip.begin()) return
        val recordingTicket = captures.begin() ?: run { clip.finish(); return }
        ticket = recordingTicket
        val id = history.begin()
        sequence = id
        var finalized = false
        audioWarning = false
        try {
            val output = MediaStoreOutputOptions.Builder(app.contentResolver,MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                .setContentValues(videoValues(System.currentTimeMillis())).build()
            handler.postDelayed(startTimeout,10_000)
            val pending = rec.prepareRecording(app,output)
            // 按实际生效的规格录音，回退后声音状态与录制保持一致。
            effective = effective.copy(audio = spec.audio)
            if (effective.audio && !hasMic()) {
                effective = effective.copy(audio = false)
                message("麦克风权限已失效，本次静音")
            }
            if (effective.audio) try {
                pending.withAudioEnabled()
            } catch (_: SecurityException) {
                effective = effective.copy(audio = false)
                message("麦克风权限已失效，本次静音")
            } catch (_: IllegalStateException) {
                effective = effective.copy(audio = false)
                message("麦克风不可用，本次静音")
            }
            val details = "${lens?.label.orEmpty()} · ${if (effect == null) "直出" else "滤镜管线"}" +
                "\n请求 · ${spec.label}\n$selection"
            active = pending.start(main) callback@{ event ->
                if (id != sequence || finalized) return@callback
                when (event) {
                    is VideoRecordEvent.Start -> {
                        handler.removeCallbacks(startTimeout)
                        clip.started()
                    }
                    is VideoRecordEvent.Status -> {
                        if (clip.phase != ClipPhase.RECORDING) return@callback
                        clip.tick(event.recordingStats.recordedDurationNanos)
                        if (effective.audio && event.recordingStats.audioStats.audioState != AudioStats.AUDIO_STATE_ACTIVE)
                            audioWarning = true
                    }
                    is VideoRecordEvent.Finalize -> {
                        finalized = true
                        handler.removeCallbacks(startTimeout)
                        handler.removeCallbacks(finalizeTimeout)
                        active = null
                        clip.finish()
                        captures.finish(recordingTicket)
                        if (!closed) {
                            view.display?.let { setRotation(it.rotation) }
                            if (!ready) handler.postDelayed(timeout,12_000)
                        }
                        val uri = event.outputResults.outputUri
                        if (uri != Uri.EMPTY && event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA) {
                            Dispatchers.IO.asExecutor().execute { runCatching { app.contentResolver.delete(uri,null,null) } }
                        }
                        if (uri != Uri.EMPTY && event.error != VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA) {
                            history.update(id,"$details\n正在读取文件规格")
                            verify(uri,id,effective,audioWarning,details,recordingTicket,event.error)
                        } else {
                            val result = videoResult(event.error,false)
                            history.update(id,"$details\n$result")
                            Toast.makeText(app,result,Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        } catch (_: Exception) {
            handler.removeCallbacks(startTimeout)
            clip.finish()
            captures.finish(ticket)
            history.update(id,"录像启动失败")
            fail("录像启动失败，请检查相机和存储空间")
        }
    }

    fun stop() {
        if (!clip.stop()) return
        handler.removeCallbacks(startTimeout)
        handler.postDelayed(finalizeTimeout,15_000)
        try { active?.stop() }
        catch (_: IllegalStateException) {
            handler.removeCallbacks(finalizeTimeout)
            clip.finish()
            captures.finish(ticket)
            history.update(sequence,"录像结束异常，请检查相册")
            runCatching { active?.close() }
            active = null
            fail("录像结束异常，请检查相册")
        }
    }

    fun close() {
        if (closed) return
        closed = true
        binding.cancel()
        effect?.let { filters?.disconnect(it) }
        stop()
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(startTimeout)
        releaseBinding()
        effect?.close()
    }

    private fun releaseBinding() {
        view.previewStreamState.removeObserver(stream)
        detachMeter?.invoke()
        detachMeter = null
        detachZoom?.invoke()
        detachZoom = null
        cameraState?.removeObserver(camera)
        val p = preview
        val c = capture
        if (p != null && c != null) runCatching { provider?.unbind(p,c) }
        cameraState = null
        preview = null
        capture = null
        recorder = null
        streaming = false
        open = false
        sessionRates = ""
        qualityKnown = null
    }
}
