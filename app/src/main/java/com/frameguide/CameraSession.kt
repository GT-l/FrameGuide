package com.frameguide

import android.app.KeyguardManager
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
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.MirrorMode
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.UseCaseGroup
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.view.doOnLayout
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import java.util.concurrent.Executor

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
    private val photo: PhotoSpec,
    private val photoInfo: PhotoInfo,
    private val filters: FilterFrames,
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
        LutPreview(grade, filters = filters, front = front) { main.execute { if (!closed) onPreviewFailure() } }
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
    private var liveBuffer: LiveBuffer? = null
    private var hdrCapture = false
    private var video: VideoCapture<Recorder>? = null
    private var zoomSettledMs = -1L
    private val gate = FrameGate()
    private val clearPose = Runnable {
        onPose(emptyList())
        onAlignment(null)
    }
    private val preview = Preview.Builder().build()
    /** 绑定时按拍照规格创建；绑定失败会逐级回退到默认规格。 */
    private var capture: ImageCapture? = null
    /** 当前绑定是否同时输出 RAW。 */
    private var rawCapture = false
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
        liveBuffer?.setRunning(ready)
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
        val base = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        if (!cameraProvider.hasCamera(base)) {
            onStatus(false, "未找到此镜头，请切换相机")
            return
        }
        provider = cameraProvider
        // 镜头与输出格式都按设备实际能力落规格，不支持的项逐项退回。
        val lenses = PhotoCapability.lenses(cameraProvider, front)
        var spec = photo.normalized()
        var selector = base
        if (spec.lens.isNotEmpty()) {
            val chosen = PhotoCapability.selector(base, spec.lens)
            if (lenses.none { it.key == spec.lens } ||
                !runCatching { cameraProvider.hasCamera(chosen) }.getOrDefault(false)) {
                spec = spec.copy(lens = "")
                message("所选镜头不可用，已改用默认镜头")
            } else selector = chosen
        }
        val info = runCatching { cameraProvider.getCameraInfo(selector) }.getOrNull()
            ?: runCatching { cameraProvider.getCameraInfo(base) }.getOrNull()
        val formats = info?.let {
            runCatching { ImageCapture.getImageCaptureCapabilities(it).supportedOutputFormats }.getOrNull()
        } ?: emptySet()
        val canRaw = formats.contains(ImageCapture.OUTPUT_FORMAT_RAW_JPEG)
        val canHdr = formats.contains(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
        if (spec.raw && !canRaw) { spec = spec.copy(raw = false); message("当前镜头不支持 RAW，已按 JPEG 保存") }
        if (spec.hdr && !canHdr) { spec = spec.copy(hdr = false); message("当前镜头不支持 HDR 照片，已按 JPEG 保存") }
        photoInfo.limits = PhotoLimits(canRaw, canHdr, lenses)
        val rotation = view.display.rotation
        preview.targetRotation = rotation
        analysis.targetRotation = rotation
        preview.setSurfaceProvider(view.surfaceProvider)
        val width = view.width
        val height = view.height
        // 分析线程只写本帧的匹配结果。与关节一起经过时间戳和会话检查。
        var match: Pair<SceneTracker, Alignment>? = null
        val sampling = Sampling()
        var skipped = 0
        var modelMs = 0L
        filters.connect(lut ?: this)
        val infer: (android.graphics.Bitmap) -> List<Joint> = { image ->
            val start = SystemClock.elapsedRealtime()
            if (lut == null) filters.sample(this) { FilterFrames.center(image, front) }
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
        var bound: Camera? = null
        photoInfo.actual = ""
        photoInfo.liveStatus = if (live) "实况暂不可用" else ""
        for ((candidate, withVideo) in spec.plans(live)) {
            try {
                val cap = PhotoCapability.capture(candidate)
                cap.targetRotation = rotation
                val rec = if (withVideo) Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.HD,
                        FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
                    .build() else null
                val vid = rec?.let { VideoCapture.Builder(it)
                    .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY).build().apply { targetRotation = rotation } }
                val group = UseCaseGroup.Builder()
                    .setViewPort(checkNotNull(view.viewPort))
                    .addUseCase(preview).addUseCase(analysis).addUseCase(cap)
                    .apply { lut?.let { addEffect(it.effect) }; vid?.let { addUseCase(it) } }
                    .build()
                val lens = if (candidate.lens.isEmpty()) base else selector
                bound = cameraProvider.bindToLifecycle(owner, lens, group)
                capture = cap
                liveBuffer = rec?.let { LiveBuffer(view.context.applicationContext, it) { state ->
                    if (!closed) photoInfo.liveStatus = state
                } }
                video = vid
                rawCapture = candidate.raw
                hdrCapture = candidate.hdr
                photoInfo.effective = candidate
                if (candidate != spec) message("拍照规格已回退，请查看相机设置中的当前输出")
                if (live && !withVideo) message("当前组合不支持实况，拍摄静态照片")
                break
            } catch (_: Exception) {
                runCatching { cameraProvider.unbindAll() }
            }
        }
        val camera = bound ?: throw IllegalStateException("相机绑定失败")
        detachZoom = zoom.bind(camera,main) { zoomSettledMs = SystemClock.elapsedRealtime() }
        detachRig = rig.bindTo(camera, checkNotNull(capture), width, height, main)
        states = camera.cameraInfo.cameraState
        states?.observe(owner, observer)
        photoInfo.actual = runCatching { capture?.resolutionInfo?.resolution }.getOrNull()
            ?.let { "${it.width}×${it.height}" } ?: ""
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
        val cap = capture ?: return
        val context = view.context.applicationContext
        val file = try {
            File.createTempFile("shot-", ".jpg", context.cacheDir)
        } catch (_: Exception) {
            message("无法创建照片，请检查存储空间")
            return
        }
        val metadata = ImageCapture.Metadata().apply { isReversedHorizontal = front }
        val out = ImageCapture.OutputFileOptions.Builder(file).setMetadata(metadata).build()
        val raw = if (rawCapture) try { File.createTempFile("raw-", ".dng", context.cacheDir) }
            catch (_: Exception) { null } else null
        if (rawCapture && raw == null) {
            file.delete()
            message("无法创建 RAW，请检查存储空间或切换 JPEG")
            return
        }
        val rawOut = raw?.let { ImageCapture.OutputFileOptions.Builder(it).setMetadata(metadata).build() }
        var rawSettled = raw == null
        var jpegSaved = false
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
        val completed = AtomicBoolean()
        val io = Dispatchers.IO.asExecutor()
        fun fail() {
            if (completed.compareAndSet(false, true)) finish("拍摄失败，请重试")
        }
        fun publish(media: LiveMedia?) {
            if (!completed.compareAndSet(false, true)) {
                media?.delete()
                return
            }
            io.execute {
                val stamp = System.currentTimeMillis()
                val output = if (hdrCapture && shot.output == PhotoOutput.CROP)
                    shot.copy(output = PhotoOutput.BOTH) else shot
                val motion = media?.motion
                var saved = false
                var motionSaved = false
                var cropFailed = false
                var count = 0
                var videoSaved = false
                try {
                    try {
                        count = publishPhoto(context.contentResolver, file, output, motion, stamp)
                        saved = true
                        motionSaved = motion != null
                    } catch (_: Exception) {
                        cropFailed = true
                        try {
                            // 成片处理异常时，优先保留未裁切的实况原件，而不是直接丢弃动态内容。
                            count = publishPhoto(context.contentResolver, file,
                                shot.copy(output = PhotoOutput.ORIGINAL), motion, stamp)
                            saved = true
                            motionSaved = motion != null
                        } catch (_: Exception) {
                            if (motion != null) runCatching {
                                count = publishPhoto(context.contentResolver, file,
                                    shot.copy(output = PhotoOutput.ORIGINAL), stamp = stamp)
                                saved = true
                            }
                        }
                    }
                    if (media != null) videoSaved = publishLiveVideo(context.contentResolver, media.video, stamp)
                } finally { media?.delete() }
                val text = when {
                    motionSaved && videoSaved && count == 2 -> "已保存实况、成片和兼容短片"
                    motionSaved && videoSaved -> "已保存实况照片；相册不识别时可播放同名短片"
                    motionSaved -> "已保存实况照片，兼容短片保存失败"
                    saved && videoSaved -> "已保存照片和实况短片（兼容模式）"
                    videoSaved -> "照片保存失败，已保留实况短片"
                    saved && media != null -> "实况保存失败，已保留静态照片"
                    saved && live -> "实况未就绪，已保存静态照片"
                    saved && cropFailed -> "处理失败，已保留原图"
                    saved && count == 2 -> "已保存原图和成片"
                    saved -> "已保存至相册 FrameGuide"
                    else -> "保存失败，请检查存储空间"
                }
                finish(text)
            }
        }
        /** DNG 单独落盘，失败只提示，不影响这一张照片。 */
        fun saveRaw() {
            if (rawSettled) return
            rawSettled = true
            val source = raw ?: return
            // 拷贝几十 MB 的 DNG 放到 IO 线程，不占用姿势分析线程。
            Dispatchers.IO.asExecutor().execute {
                val ok = runCatching { publishRaw(context.contentResolver, source) }.getOrDefault(false)
                source.delete()
                if (!ok) main.execute { if (!closed) message("RAW 保存失败") }
            }
        }
        fun dropRaw() {
            if (rawSettled) return
            rawSettled = true
            raw?.delete()
        }
        val segment = liveBuffer?.claim(file, ::publish, ::fail)
        fun photoReady() {
            if (jpegSaved) return
            jpegSaved = true
            if (segment != null) segment.photo(true) else publish(null)
        }
        fun failed() {
            dropRaw()
            // 两文件中若 RAW 写入失败但 JPEG 已是完整原件，仍应保存照片。
            if (jpegSaved || (rawCapture && MotionPhoto.isCompleteJpeg(file))) {
                photoReady()
                if (!closed) message("RAW 保存失败，已保留 JPEG")
            } else if (segment != null) segment.photo(false) else fail()
        }
        // CameraX 1.5.1 同时拍 RAW/JPEG 时待双文件处理完成后报告最终结果；
        // 不能仅凭回调中最后完成的格式分流，否则会漏掉另一个已经写好的文件。
        try {
            val callback = object : ImageCapture.OnImageSavedCallback {
                override fun onCaptureStarted() { segment?.shutter() }
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    if (rawCapture) saveRaw()
                    if (file.length() > 0 && (!rawCapture || MotionPhoto.isCompleteJpeg(file))) photoReady()
                    else failed()
                }
                override fun onError(exception: ImageCaptureException) = failed()
            }
            if (rawOut != null) cap.takePicture(rawOut, out, main, callback)
            else cap.takePicture(out, main, callback)
        } catch (_: Exception) { failed() }
    }

    fun close() {
        if (closed) return
        closed = true
        filters.disconnect(lut ?: this)
        liveBuffer?.setRunning(false)
        liveBuffer = null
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
        val uses = listOfNotNull<UseCase>(preview, analysis, capture, video).toTypedArray()
        if (uses.isNotEmpty()) runCatching { provider?.unbind(*uses) }
        lut?.close()
    }
}
