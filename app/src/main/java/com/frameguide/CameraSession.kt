package com.frameguide

import android.app.KeyguardManager
import android.content.Context
import java.io.File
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

private const val LIVE_LEAD_MS = 220L
private const val LIVE_TAIL_MS = 1100L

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
            reader.readFrame(image, start).also { modelMs = SystemClock.elapsedRealtime() - start }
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
        val liveShot = if (live) startLive(context, file, ::publish) else null
        val shoot = Runnable {
            if (closed) {
                liveShot?.abort()
                finish("拍摄失败，请重试")
                return@Runnable
            }
            try {
                capture.takePicture(out, Dispatchers.IO.asExecutor(), object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                        if (liveShot == null) publish(null) else liveShot.photoSaved()
                    }
                    override fun onError(exception: ImageCaptureException) {
                        liveShot?.abort()
                        finish("拍摄失败，请重试")
                    }
                })
            } catch (_: Exception) {
                liveShot?.abort()
                finish("相机尚未就绪")
            }
        }
        // 实况照片先让录像出几帧再按快门，视频里才有快门之前的一小段。
        if (liveShot == null) shoot.run() else handler.postDelayed(shoot, LIVE_LEAD_MS)
    }

    /** 实况照片：快门前开始录像，照片落盘后继续录一小段，再与原图合成。 */
    private fun startLive(context: Context, still: File, publish: (File?) -> Unit): LiveShot? {
        val rec = recorder ?: return null
        val clip = try { File.createTempFile("live-", ".mp4", context.cacheDir) }
        catch (_: Exception) { return null }
        var shot: LiveShot? = null
        return try {
            val recording = rec.prepareRecording(context, FileOutputOptions.Builder(clip).build())
                .start(main) { event -> if (event is VideoRecordEvent.Finalize) shot?.finalize(event.error) }
            shot = LiveShot(still, clip, recording, publish)
            shot
        } catch (_: Exception) {
            clip.delete()
            null
        }
    }

    private inner class LiveShot(
        private val still: File, private val clip: File, private val recording: Recording,
        private val onDone: (File?) -> Unit
    ) {
        private val done = AtomicBoolean(false)
        fun photoSaved() {
            handler.postDelayed({ runCatching { recording.stop() } }, LIVE_TAIL_MS)
        }
        fun finalize(error: Int) {
            if (!done.compareAndSet(false, true)) return
            worker.execute {
                val motion = if (error == VideoRecordEvent.Finalize.ERROR_NONE && clip.length() > 0) {
                    val dest = runCatching { File.createTempFile("motion-", ".jpg", still.parentFile) }.getOrNull()
                    if (dest != null && MotionPhoto.build(still, clip, dest)) dest else { dest?.delete(); null }
                } else null
                clip.delete()
                onDone(motion)
            }
        }
        fun abort() {
            if (!done.compareAndSet(false, true)) return
            runCatching { recording.stop() }
            clip.delete()
        }
    }

    fun close() {
        if (closed) return
        closed = true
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
