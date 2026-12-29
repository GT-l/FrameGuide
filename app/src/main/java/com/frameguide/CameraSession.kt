package com.frameguide

import android.app.KeyguardManager
import android.content.Context
import java.io.File
import android.media.MediaMetadataRetriever
import android.os.PowerManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.MirrorMode
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.AspectRatio
import androidx.camera.core.UseCaseGroup
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.view.doOnLayout
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import java.util.concurrent.Executor

/** 编码器迟迟不启动时不再等，直接拍照：这一张退化成普通照片。 */
private const val LIVE_START_TIMEOUT_MS = 1500L
/** 编码器启动后到按下快门的间隔，保证视频里有快门之前的画面。 */
private const val LIVE_LEAD_MS = 250L
/** 照片落盘后继续录制的时长。 */
private const val LIVE_TAIL_MS = 1100L
/** 停止录制后 Finalize 迟迟不到：按录制失败处理，但仍然保存照片。 */
private const val LIVE_FINALIZE_TIMEOUT_MS = 5000L
/** 主图时间戳不贴到片尾，留出一帧余量，避免读取方定位到视频之外。 */
private const val LIVE_PTS_MARGIN_US = 100_000L

/** 一次前台绑定对应一个实例。销毁后，异步到达的绑定、识别和拍照回调全部失效。 */
internal class CameraSession(
    private val owner: LifecycleOwner,
    private val view: PreviewView,
    private val worker: Executor,
    private val reader: PoseReader,
    private val front: Boolean,
    private val zoom: CameraZoom,
    private val rig: CameraRig,
    private val live: Boolean,
    initialGrade: Grade?,
    private val onPreviewFailure: () -> Unit,
    private val onSaving: (Boolean) -> Unit,
    private val onAlignment: (Alignment?) -> Unit,
    private val onTiming: (Long, Boolean, AnalysisCost) -> Unit,
    private val onPose: (List<Joint>) -> Unit,
    private val onStatus: (ready: Boolean, error: String) -> Unit,
    private val message: (String) -> Unit
) {
    private val main = view.context.mainExecutor
    private val handler = Handler(Looper.getMainLooper())
    private val lut = initialGrade?.let { grade ->
        LutPreview(grade) { main.execute { if (!closed) onPreviewFailure() } }
    }
    fun updatePreview(grade: Grade) { lut?.grade = grade }
    private class Sample(val frame: FrameGeometry, val result: CompletableDeferred<ColorProfile>)
    private val pending = AtomicReference<Sample?>(null)
    suspend fun sampleColor(frame: FrameGeometry): ColorProfile {
        check(ready && !closed) { "请先开启相机" }
        val request = Sample(frame,CompletableDeferred())
        check(pending.compareAndSet(null,request)) { "正在采样" }
        return try {
            withTimeoutOrNull(3500) { request.result.await() } ?: error("取景超时，请重试")
        } finally { pending.compareAndSet(request,null) }
    }

    private var detachZoom: (() -> Unit)? = null
    private var detachRig: (() -> Unit)? = null
    private var recorder: Recorder? = null
    private var video: VideoCapture<Recorder>? = null
    private var zoomSettledMs = -1L
    private val gate = FrameGate()
    private val clearPose = Runnable {
        onPose(emptyList())
        onAlignment(null)
    }
    private val preview = Preview.Builder().build()
    private val capture = ImageCapture.Builder().build()
    private val analysis = ImageAnalysis.Builder()
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .build()
    private var provider: ProcessCameraProvider? = null
    private var states: LiveData<CameraState>? = null
    private var closed = false
    private var ready = false
    private var saving = false
    @Volatile private var tracker: SceneTracker? = null
    /** 正在进行的实况拍摄。会话关闭时用它收尾，保证照片不会因为录像中断而丢失。 */
    @Volatile private var activeLive: LiveShot? = null

    fun lockBackground(lock: Boolean, geometry: FrameGeometry) {
        val old = tracker
        tracker = if (lock && !closed) SceneTracker(front, geometry) else null
        old?.let { worker.execute(it::close) }
        onAlignment(null)
    }
    private var analysisError = ""
    private val observer = Observer<CameraState> { state ->
        ready = state.type == CameraState.Type.OPEN && state.error == null
        if (!ready) {
            handler.removeCallbacks(clearPose)
            clearPose.run()
        }
        onStatus(ready, when {
            state.error != null -> "相机暂不可用，请关闭其他相机应用后重试"
            state.type == CameraState.Type.PENDING_OPEN -> "等待相机可用，请关闭其他相机应用"
            ready -> analysisError
            else -> ""
        })
    }

    fun start() {
        val future = ProcessCameraProvider.getInstance(view.context)
        future.addListener({
            if (!closed) view.doOnLayout {
                if (!closed) try {
                    bind(future.get())
                } catch (_: Exception) {
                    close()
                    if (lut != null) onPreviewFailure()
                    else onStatus(false, "无法连接相机，请检查权限后重试")
                }
            }
        }, main)
    }

    private fun bind(cameraProvider: ProcessCameraProvider) {
        val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        if (!cameraProvider.hasCamera(selector)) {
            onStatus(false, "未找到此镜头，请切换相机")
            return
        }
        provider = cameraProvider
        val rotation = view.display.rotation
        preview.targetRotation = rotation
        capture.targetRotation = rotation
        analysis.targetRotation = rotation
        preview.setSurfaceProvider(view.surfaceProvider)
        val width = view.width
        val height = view.height
        // 分析线程只写本帧的匹配结果。与关节一起经过时间戳和会话检查。
        var match: Pair<SceneTracker, Alignment>? = null
        val sampling = Sampling()
        var skipped = 0
        var modelMs = 0L
        val infer: (android.graphics.Bitmap) -> List<Joint> = { image ->
            val start = SystemClock.elapsedRealtime()
            reader.readFrame(image, start).also {
                modelMs = SystemClock.elapsedRealtime() - start
                if (reader.consumeGpuFallback()) main.execute { if (!closed) message("GPU 推理不可用，已改用 CPU") }
            }
        }
        val power = view.context.getSystemService(PowerManager::class.java)
        var thermal = power.currentThermalStatus
        var lastCheck = 0L
        analysis.setAnalyzer(worker, PoseAnalyzer(
            detect = { proxy ->
                val scene = tracker
                // 锁定后保持特征坐标系不变。
                val edge = if (scene != null) 480 else sampling.limit(thermal)
                // 采样请求若在本帧推理途中到达，留给下一帧处理。
                if (scene == null && pending.get() == null) {
                    reader.detectFrame(proxy,width,height,front,edge,readPose = infer)
                } else reader.detectFrame(proxy,width,height,front,edge,readPose = infer) { image, joints ->
                    pending.getAndSet(null)?.let { request ->
                        try { request.result.complete(ColorProfile.sample(image,request.frame,front)) }
                        catch (e: Exception) { request.result.completeExceptionally(e) }
                    }
                    match = scene?.let { it to it.analyze(image, joints) }
                }
            },
            onFrame = { frame ->
                val cost = AnalysisCost(SystemClock.elapsedRealtime() - frame.startedMs, modelMs, skipped)
                skipped = 0
                sampling.record(cost.workerMs)
                val result = match
                match = null
                main.execute { deliver(frame, result, cost) }
            },
            accept = { now ->
                if (now-lastCheck >= 2000) {
                    thermal = power.currentThermalStatus
                    lastCheck = now
                }
                sampling.allow(now, thermal).also { if (!it) skipped++ }
            },
            onFailure = {
                main.execute {
                    if (!closed) {
                        analysis.clearAnalyzer()
                        clearPose.run()
                        analysisError = "姿势分析暂停，仍可拍照"
                        if (ready) onStatus(true, analysisError)
                    }
                }
            }
        ))
        if (live) {
            val rec = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.HD,
                    FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
                .setAspectRatio(AspectRatio.RATIO_4_3).build()
            recorder = rec
            video = VideoCapture.Builder(rec).setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY).build()
        }
        fun group() = UseCaseGroup.Builder()
            .setViewPort(checkNotNull(view.viewPort))
            .addUseCase(preview).addUseCase(analysis).addUseCase(capture)
            .apply { lut?.let { addEffect(it.effect) }; video?.let { addUseCase(it) } }
            .build()
        val camera = try {
            cameraProvider.bindToLifecycle(owner, selector, group())
        } catch (e: Exception) {
            if (video == null) throw e
            video = null
            recorder = null
            message("当前镜头不支持实况照片，已关闭")
            cameraProvider.bindToLifecycle(owner, selector, group())
        }
        detachZoom = zoom.bind(camera,main) { zoomSettledMs = SystemClock.elapsedRealtime() }
        detachRig = rig.bindTo(camera,capture,width,height,main)
        states = camera.cameraInfo.cameraState
        states?.observe(owner, observer)
    }

    private fun deliver(frame: FrameResult, match: Pair<SceneTracker, Alignment>?, cost: AnalysisCost) {
        val now = SystemClock.elapsedRealtime()
        if (closed || !ready) return
        val accepted = !zoom.pending && frame.startedMs > zoomSettledMs && gate.accept(frame, now)
        onTiming(now-frame.startedMs, accepted, cost)
        if (!accepted) return
        if (match != null && match.first === tracker) onAlignment(match.second)
        handler.removeCallbacks(clearPose)
        onPose(frame.joints)
        if (frame.joints.isNotEmpty() || match != null) {
            handler.postDelayed(clearPose, FRAME_LIFETIME_MS - (now - frame.startedMs))
        }
    }

    fun takePicture(shot: Shot) {
        if (closed || !ready || saving) return
        if (!view.context.getSystemService(PowerManager::class.java).isInteractive ||
            view.context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        val context = view.context.applicationContext
        val file = try {
            File.createTempFile("shot-", ".jpg", context.cacheDir)
        } catch (_: Exception) {
            message("无法创建照片，请检查存储空间")
            return
        }
        val out = ImageCapture.OutputFileOptions.Builder(file)
            .setMetadata(ImageCapture.Metadata().apply { isReversedHorizontal = front }).build()
        saving = true
        onSaving(true)
        fun finish(text: String) {
            file.delete()
            main.execute {
                saving = false
                if (!closed) {
                    onSaving(false)
                    message(text)
                }
            }
        }
        fun publish(motion: File?) {
            try {
                val count = publishPhoto(context.contentResolver, file, shot, motion)
                finish(when {
                    motion != null -> "已保存实况照片和成片"
                    count == 2 -> "已保存原图和成片"
                    else -> "已保存至相册 FrameGuide"
                })
            } catch (e: Exception) {
                finish(if (e.cause is OutOfMemoryError) "照片过大，请切换到仅原图再拍"
                    else "保存失败，请检查存储空间")
            } finally { motion?.delete() }
        }
        // 照片回调在 IO 线程，统一回到主线程再推进状态机。
        val shoot: ((() -> Unit), (() -> Unit)) -> Unit = { onSaved, onError ->
            if (closed) onError()
            else try {
                capture.takePicture(out, Dispatchers.IO.asExecutor(), object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(result: ImageCapture.OutputFileResults) { main.execute(onSaved) }
                    override fun onError(exception: ImageCaptureException) { main.execute(onError) }
                })
            } catch (_: Exception) { onError() }
        }
        val liveShot = if (live) startLive(
            context, file, shoot,
            publish = { motion -> activeLive = null; publish(motion) },
            fail = { activeLive = null; finish("拍摄失败，请重试") }
        ) else null
        // 拿不到录像器或启动失败时退回普通照片，不因为实况不可用而丢这一张。
        if (liveShot == null) shoot({ publish(null) }, { finish("拍摄失败，请重试") })
    }

    /**
     * 实况照片：先开始录像，等编码器真正出帧后按下快门，照片落盘后继续录一小段，再与原图合成。
     * 录像结束、照片回调两条线互相独立，任何一条先到都不会让照片丢失。
     */
    private fun startLive(
        context: Context, still: File, shoot: ((() -> Unit), (() -> Unit)) -> Unit,
        publish: (File?) -> Unit, fail: () -> Unit
    ): LiveShot? {
        val rec = recorder ?: return null
        val clip = try { File.createTempFile("live-", ".mp4", context.cacheDir) }
        catch (_: Exception) { return null }
        val shot = LiveShot(still, clip, shoot, publish, fail)
        return try {
            val recording = rec.prepareRecording(context, FileOutputOptions.Builder(clip).build())
                .start(main) { event ->
                    when (event) {
                        is VideoRecordEvent.Start -> shot.onStart()
                        is VideoRecordEvent.Finalize -> shot.onFinalize(event.error)
                        else -> Unit
                    }
                }
            shot.attach(recording)
            shot.begin()
            activeLive = shot
            shot
        } catch (_: Exception) {
            shot.discard()
            null
        }
    }

    /**
     * 实况拍摄状态机。所有入口都在主线程（录像事件用主线程执行器，照片回调先切回主线程）。
     * 只有「照片结果已知」且「录像已结束」才收尾，照片因此不会因为录像提前结束而丢失。
     */
    private inner class LiveShot(
        private val still: File,
        private val clip: File,
        private val shoot: ((() -> Unit), (() -> Unit)) -> Unit,
        private val onDone: (File?) -> Unit,
        private val onFail: () -> Unit
    ) {
        private var recording: Recording? = null
        private var started = false
        private var shotFired = false
        /** 0 未完成，1 已保存，2 失败。 */
        private var photo = 0
        /** 录像结束的错误码，null 表示还没结束。 */
        private var finalError: Int? = null
        private var stopRequested = false
        private var finished = false
        private var clipGone = false
        private var startedAtMs = 0L
        private var shutterAtMs = 0L

        private val startTimeout = Runnable { fire() }
        private val lead = Runnable { fire() }
        private val tail = Runnable { requestStop() }
        private val finalizeTimeout = Runnable { onFinalize(VideoRecordEvent.Finalize.ERROR_UNKNOWN) }

        fun attach(recording: Recording) { this.recording = recording }

        fun begin() { handler.postDelayed(startTimeout, LIVE_START_TIMEOUT_MS) }

        /** 编码器真正开始出帧：记下起点，再留一小段快门前的画面。 */
        fun onStart() {
            if (finished || started) return
            started = true
            startedAtMs = SystemClock.elapsedRealtime()
            handler.removeCallbacks(startTimeout)
            handler.postDelayed(lead, LIVE_LEAD_MS)
        }

        private fun fire() {
            if (finished || shotFired) return
            shotFired = true
            handler.removeCallbacks(startTimeout)
            handler.removeCallbacks(lead)
            shutterAtMs = SystemClock.elapsedRealtime()
            shoot({ onPhotoSaved() }, { onPhotoError() })
        }

        private fun onPhotoSaved() {
            if (finished) return
            photo = 1
            handler.postDelayed(tail, LIVE_TAIL_MS)
            settle()
        }

        private fun onPhotoError() {
            if (finished) return
            photo = 2
            finishAll()
            runCatching { recording?.stop() }
            discardClip()
            onFail()
        }

        private fun requestStop() {
            if (finished) return
            handler.removeCallbacks(tail)
            if (finalError != null) { settle(); return }
            if (stopRequested) return
            stopRequested = true
            // Finalize 迟迟不到也按结束处理：宁可只保存照片，也不能把这一张丢掉。
            handler.postDelayed(finalizeTimeout, LIVE_FINALIZE_TIMEOUT_MS)
            runCatching { recording?.stop() }
        }

        fun onFinalize(error: Int) {
            if (finished) return
            finalError = error
            handler.removeCallbacks(finalizeTimeout)
            // 录像在按下快门之前就结束（启动失败或被系统打断）：立刻拍照，退化为普通照片。
            if (!shotFired) fire() else settle()
        }

        /** 会话关闭：还没按快门就作废；已经拍过就尽快停录并等收尾。 */
        fun onSessionClosed() {
            if (finished) return
            if (!shotFired) {
                finishAll()
                runCatching { recording?.stop() }
                discardClip()
                onFail()
            } else {
                handler.removeCallbacks(tail)
                requestStop()
            }
        }

        fun discard() {
            finishAll()
            runCatching { recording?.stop() }
            discardClip()
        }

        private fun settle() {
            if (finished) return
            val error = finalError ?: return
            if (photo == 0) return
            finishAll()
            if (photo == 2) {
                discardClip()
                onFail()
                return
            }
            worker.execute {
                val motion = if (error == VideoRecordEvent.Finalize.ERROR_NONE && clip.length() > 0) {
                    val dest = runCatching { File.createTempFile("motion-", ".jpg", still.parentFile) }.getOrNull()
                    if (dest != null && MotionPhoto.build(still, clip, dest, presentationUs())) dest
                    else { dest?.delete(); null }
                } else null
                discardClip()
                onDone(motion)
            }
        }

        private fun finishAll() {
            finished = true
            handler.removeCallbacks(startTimeout)
            handler.removeCallbacks(lead)
            handler.removeCallbacks(tail)
            handler.removeCallbacks(finalizeTimeout)
        }

        private fun discardClip() {
            if (clipGone) return
            clipGone = true
            runCatching { clip.delete() }
        }

        /** 主图在视频里的时间位置：快门时刻减去编码器起点，钳在片长内。 */
        private fun presentationUs(): Long {
            if (!started || shutterAtMs < startedAtMs) return 0L
            val raw = (shutterAtMs - startedAtMs) * 1000L
            val durationUs = runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(clip.absolutePath)
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.times(1000L)
                } finally { retriever.release() }
            }.getOrNull() ?: 0L
            if (durationUs <= 0L) return raw
            return raw.coerceIn(0L, (durationUs - LIVE_PTS_MARGIN_US).coerceAtLeast(0L))
        }
    }

    fun close() {
        if (closed) return
        closed = true
        activeLive?.onSessionClosed()
        activeLive = null
        pending.getAndSet(null)?.result?.completeExceptionally(IllegalStateException("取景已中断"))
        val old = tracker
        tracker = null
        old?.let { worker.execute(it::close) }
        handler.removeCallbacks(clearPose)
        detachZoom?.invoke()
        detachZoom = null
        detachRig?.invoke()
        detachRig = null
        states?.removeObserver(observer)
        analysis.clearAnalyzer()
        val bound = video
        if (bound == null) provider?.unbind(preview, analysis, capture)
        else provider?.unbind(preview, analysis, capture, bound)
        lut?.close()
    }
}
