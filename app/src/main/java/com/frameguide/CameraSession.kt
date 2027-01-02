package com.frameguide

import android.app.KeyguardManager
import java.io.File
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.UseCase
import androidx.camera.core.UseCaseGroup
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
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
    private val audio: Boolean,
    private val photo: PhotoSpec,
    private val photoInfo: PhotoInfo,
    private val filters: FilterFrames,
    initialGrade: Grade?,
    private val onPreviewFailure: () -> Unit,
    private val onCaptureTiming: (CaptureTiming) -> Unit,
    private val onShutter: () -> Unit,
    private val captures: CaptureJournal,
    private val onAlignment: (Alignment?) -> Unit,
    private val onTiming: (Long, Boolean, AnalysisCost) -> Unit,
    private val onPose: (List<Joint>) -> Unit,
    private val onStatus: (ready: Boolean, error: String) -> Unit,
    private val message: (String) -> Unit
) {
    @Volatile var depthRequest: DepthRequest? = null
        set(value) {
            if (field != value) depthFrame = null
            field = value
        }
    var depthFrame by androidx.compose.runtime.mutableStateOf<DepthFrame?>(null)
        private set
    private val foodProbe = FoodProbe(view.context.applicationContext)
    var foodDetected by androidx.compose.runtime.mutableStateOf(false)
        private set
    private var sceneCoach = LandscapeCoach()
    private var lastScene: SceneRequest? = null
    private var resetMs = -1L
    private val expireAdvice = Runnable { advice = ""; foodDetected = false }
    fun invalidateGuidance() {
        resetMs = SystemClock.elapsedRealtime()
        handler.removeCallbacks(clearPose)
        handler.removeCallbacks(expireAdvice)
        advice = ""
        foodDetected = false
        if (landscape != null) worker.execute { lastScene = null }
    }
    @Volatile var landscape: SceneRequest? = null
        set(value) {
            if (field == value || closed) return
            if (value == null) {
                worker.execute {
                    foodProbe.clear()
                    sceneCoach = LandscapeCoach()
                }
            }
            handler.removeCallbacks(expireAdvice)
            advice = ""
            foodDetected = false
            field = value
        }
    var advice by androidx.compose.runtime.mutableStateOf("")
        private set
    @Volatile var needsPose = true
    private val main = view.context.mainExecutor
    private val staging = view.context.applicationContext.noBackupFilesDir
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
        onAlignment(null)
        onPose(emptyList())
    }
    @Volatile var metering = false
    @Volatile private var stillReading: Reading? = null
    @Volatile private var physicalId: String? = null

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun previewWithMeter(): Preview {
        val builder = Preview.Builder()
        Camera2Interop.Extender(builder).setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
            private var next = 0L
            @Suppress("DEPRECATION")
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                meterFeed.observe?.invoke(result)
                if (!metering) return
                val intent = request[CaptureRequest.CONTROL_CAPTURE_INTENT]
                val still = intent == CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE ||
                    intent == CaptureRequest.CONTROL_CAPTURE_INTENT_ZERO_SHUTTER_LAG
                val now = SystemClock.elapsedRealtime()
                if (!still && now < next) return
                val id = physicalId
                val frame = if (id == null) result else result.physicalCameraResults[id] ?: return
                val reading = runCatching { Reading.from(frame) }.getOrNull() ?: return
                if (still) {
                    stillReading = reading
                    return
                }
                next = now+500
                main.execute { if (!closed && metering && id == physicalId) rig.pro.observe(reading) }
            }
        })
        return builder.build()
    }
    private val meterFeed = MeterFeed()
    private val preview = previewWithMeter()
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
    private var pendingShot: Long? = null
    // Unbind normally delivers cancellation. Release only this ticket if a driver loses the callback.
    private val abandoned = Runnable {
        pendingShot?.let { captures.finish(it) }
        pendingShot = null
    }
    @Volatile private var tracker: SceneTracker? = null

    fun lockBackground(lock: Boolean, geometry: FrameGeometry) {
        val old = tracker
        tracker = if (lock && !closed) SceneTracker(front, geometry) else null
        old?.let { worker.execute(it::close) }
        onAlignment(null)
    }
    private var analysisError = ""
    private val binding = PreviewBinding(view,owner)
    private val timeout = Runnable {
        if (!closed && !ready) connectionFailed("取景连接超时，请重试或切换镜头")
    }
    private var device: CameraState? = null
    private var streaming = false
    private val stream = Observer<PreviewView.StreamState> {
        streaming = it == PreviewView.StreamState.STREAMING
        updateReady()
    }
    private val observer = Observer<CameraState> { state ->
        device = state
        updateReady()
    }

    private fun updateReady() {
        if (closed) return
        val state = device
        val wasReady = ready
        ready = streaming && state?.type == CameraState.Type.OPEN && state.error == null
        if (ready) handler.removeCallbacks(timeout)
        else if (wasReady) handler.postDelayed(timeout,12_000)
        liveBuffer?.setRunning(ready)
        if (!ready && wasReady) {
            handler.removeCallbacks(clearPose)
            clearPose.run()
        }
        onStatus(ready, when {
            state?.error != null -> "相机暂不可用，请关闭其他相机应用后重试"
            state?.type == CameraState.Type.PENDING_OPEN -> "等待相机可用，请关闭其他相机应用"
            ready -> analysisError
            else -> ""
        })
    }

    private fun connectionFailed(reason: String) {
        if (closed) return
        close()
        onStatus(false,reason)
        if (lut != null) onPreviewFailure()
    }

    fun start() {
        if (closed) return
        handler.postDelayed(timeout,12_000)
        val failure = "无法连接相机，请检查权限后重试"
        val future = try { ProcessCameraProvider.getInstance(view.context) }
            catch (_: Exception) { connectionFailed(failure); return }
        future.addListener({
            binding.schedule {
                try { bind(future.get()) }
                catch (_: Exception) { connectionFailed(failure) }
            }
        },main)
    }

    private fun bind(cameraProvider: ProcessCameraProvider) {
        val base = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        if (!cameraProvider.hasCamera(base)) {
            handler.removeCallbacks(timeout)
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
        val power = view.context.getSystemService(PowerManager::class.java)
        var thermal = power.currentThermalStatus
        var nextScene = 0L
        var nextDepth = 0L
        val depthWork = Defocus.Scratch()
        var modelMs = 0L
        filters.connect(lut ?: this)
        val infer: (android.graphics.Bitmap) -> List<Joint> = { image ->
            val start = SystemClock.elapsedRealtime()
            depthRequest?.takeIf { start >= nextDepth }?.let { request ->
                nextDepth = start + 100
                val layer = if (thermal >= PowerManager.THERMAL_STATUS_MODERATE) null else try {
                    Defocus.layer(image,request,depthWork)
                } catch (e: RuntimeException) { null }
                if (SystemClock.elapsedRealtime()-start>50) nextDepth = start+220
                main.execute {
                    if (!closed && depthRequest == request && SystemClock.elapsedRealtime()-start < 250) depthFrame = DepthFrame(request,layer)
                    else layer?.recycle()
                }
            }
            landscape?.takeIf { start >= nextScene }?.let { request ->
                if (lastScene !== request) {
                    lastScene = request
                    sceneCoach = LandscapeCoach()
                }
                nextScene = start+300
                val automatic = foodProbe.check(image,request,start,thermal < PowerManager.THERMAL_STATUS_MODERATE)
                val tip = sceneCoach.observe(image,if (automatic) request.copy(food = true) else request,start)
                main.execute {
                    if (!closed && ready && start > resetMs && landscape === request && SystemClock.elapsedRealtime()-start < FRAME_LIFETIME_MS) {
                        handler.removeCallbacks(expireAdvice)
                        if (tip.isNotEmpty() || automatic) handler.postDelayed(expireAdvice,1200)
                        foodDetected = automatic
                        advice = tip
                    }
                }
            }
            if (lut == null) filters.sample(this) { FilterFrames.center(image, front) }
            if (!needsPose && tracker == null) {
                modelMs = 0L
                emptyList()
            } else reader.readFrame(image, start).also {
                modelMs = SystemClock.elapsedRealtime() - start
                if (reader.consumeGpuFallback()) main.execute { if (!closed) message("GPU 推理不可用，已改用 CPU") }
            }
        }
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
                if (!needsPose && (depthRequest == null || now < nextDepth) && (landscape == null || now < nextScene) && tracker == null && pending.get() == null &&
                    (lut != null || filters.frame.subscriptionCount.value == 0)) return@PoseAnalyzer false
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
            val owned = mutableListOf<UseCase>(preview,analysis)
            try {
                val cap = PhotoCapability.capture(candidate, withVideo)
                cap.targetRotation = rotation
                val rec = if (withVideo) Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.HD,
                        FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
                    .build() else null
                val vid = rec?.let { VideoCapture.Builder(it)
                    .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY).build().apply { targetRotation = rotation } }
                owned.add(cap)
                if (vid != null) owned.add(vid)
                val group = UseCaseGroup.Builder()
                    .setViewPort(checkNotNull(view.viewPort))
                    .addUseCase(preview).addUseCase(analysis).addUseCase(cap)
                    .apply { lut?.let { addEffect(it.effect) }; vid?.let { addUseCase(it) } }
                    .build()
                val lens = if (candidate.lens.isEmpty()) base else selector
                bound = cameraProvider.bindToLifecycle(owner, lens, group)
                capture = cap
                liveBuffer = rec?.let {
                    val mic = audio && view.context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                    LiveBuffer(view.context.applicationContext, it, audio = mic) { state ->
                        if (!closed) photoInfo.liveStatus = state
                    }
                }
                video = vid
                rawCapture = candidate.raw
                hdrCapture = candidate.hdr
                physicalId = candidate.lens.takeIf { it.startsWith("P:") }?.substringAfterLast(':')
                photoInfo.effective = candidate
                if (candidate != spec) message("拍照规格已回退，请查看相机设置中的当前输出")
                if (live && !withVideo) message("当前组合不支持实况，拍摄静态照片")
                break
            } catch (_: Exception) {
                bound = null
                capture = null
                video = null
                liveBuffer = null
                runCatching { cameraProvider.unbind(*owned.toTypedArray()) }
            }
        }
        val camera = bound ?: throw IllegalStateException("相机绑定失败")
        photoInfo.logicalId = PhotoCapability.cameraId(camera.cameraInfo)
        detachZoom = zoom.bind(camera,main) { zoomSettledMs = SystemClock.elapsedRealtime() }
        val detach = rig.bindTo(camera, checkNotNull(capture), view, main, physicalId ?: photoInfo.logicalId,meterFeed,physicalId)
        val detachPro = runCatching {
            rig.pro.attach(camera, view.context.getSystemService(android.hardware.camera2.CameraManager::class.java),photoInfo.effective.lens,main)
        }.getOrNull()
        detachRig = { detachPro?.invoke(); detach() }
        states = camera.cameraInfo.cameraState
        view.previewStreamState.observe(owner,stream)
        states?.observe(owner, observer)
        photoInfo.actual = runCatching { capture?.resolutionInfo?.resolution }.getOrNull()
            ?.let { "${it.width}×${it.height}" } ?: ""
    }

    private fun deliver(frame: FrameResult, match: Pair<SceneTracker, Alignment>?, cost: AnalysisCost) {
        val now = SystemClock.elapsedRealtime()
        if (closed || !ready) return
        val accepted = !zoom.pending && frame.startedMs > maxOf(zoomSettledMs,resetMs) && gate.accept(frame, now)
        onTiming(now-frame.startedMs, accepted, cost)
        if (!accepted) return
        if (match != null && match.first === tracker) onAlignment(match.second)
        handler.removeCallbacks(clearPose)
        onPose(frame.joints)
        if (frame.joints.isNotEmpty() || match != null) {
            handler.postDelayed(clearPose, FRAME_LIFETIME_MS - (now - frame.startedMs))
        }
    }

    var burst by androidx.compose.runtime.mutableStateOf<Burst?>(null)
        private set
    val repeatReady get() = burst == null && captures.available(this)
    fun stopBurst() { burst?.stop() }

    private val simpleJpeg get() = !live && !rawCapture && !hdrCapture && !photo.highRes &&
        !photo.raw && !photo.hdr && !metering && rig.pro.values.iso == null && rig.flash == FlashChoice.OFF

    fun startBurst(shot: Shot): () -> Unit {
        if (captures.busy || burst != null || !simpleJpeg || shot.depth != null) {
            message("连拍需普通 JPEG、关闭实况和闪光灯，且没有待保存照片")
            return {}
        }
        val run = Burst(shot)
        burst = run
        advance(run)
        return { run.stop() }
    }

    private fun advance(run: Burst) {
        if (burst !== run) return
        val eligible = !closed && ready && !zoom.pending && simpleJpeg && !rig.pro.applying
        val finished = run.advance(eligible,captures,this) {
            takePicture(run.shot,rapid = true,run = run)
            saving
        }
        if (finished) {
            burst = null
            if (!closed && run.received > 0) message("连拍结束 · 已存 ${run.saved} / ${run.received} 张")
        }
    }

    fun takePicture(shot: Shot, rapid: Boolean = false, run: Burst? = null, mode: String = "auto", click: Long? = null) {
        val timing = CaptureTiming(live,shot.grade?.active == true,click)
        val overlap = rapid && simpleJpeg && shot.depth == null
        if (burst !== run || (run != null && !overlap)) return
        if (closed || !ready || saving || (if (overlap) !captures.available(this) else captures.busy) ||
            !owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        if (view.context.checkSelfPermission(android.Manifest.permission.CAMERA) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            onStatus(false,"相机权限已失效，请重新授权")
            return
        }
        if (!view.context.getSystemService(PowerManager::class.java).isInteractive ||
            view.context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        val cap = capture ?: return
        if (rig.pro.applying) { message("相机参数调整中，请稍后再拍"); return }
        timing.profile = if (run != null) "burst" else mode
        timing.resolution = photoInfo.actual
        stillReading = null
        val report = if (metering) CaptureReport(Reading(rig.pro.values,rig.ev),rig.pro.latest,
            null,null,rig.pro.limits,rig.limits,zoom.ratio,front) else null
        val companion = rig.companionVideo
        val context = view.context.applicationContext
        // CameraX creates the destination itself. Leave completed JPEGs in private
        // storage across process death; never automatically expose an uncropped original.
        val file = StagedJpeg.next(staging)
        val metadata = ImageCapture.Metadata().apply { isReversedHorizontal = front }
        val out = ImageCapture.OutputFileOptions.Builder(file).setMetadata(metadata).build()
        val raw = if (rawCapture) File(context.cacheDir,"raw-${file.nameWithoutExtension}.dng") else null
        val rawOut = raw?.let { ImageCapture.OutputFileOptions.Builder(it).setMetadata(metadata).build() }
        var rawSettled = raw == null
        var jpegSaved = false
        val ticket = (if (overlap) captures.beginPhoto(this) else captures.begin()) ?: return
        pendingShot = ticket
        saving = true
        timing.feedback()
        val stamp = System.currentTimeMillis()
        var lowSpace = false
        fun finish(text: String) {
            if (timing.success || !jpegSaved) file.delete()
            main.execute {
                if (pendingShot == ticket) {
                    handler.removeCallbacks(abandoned)
                    pendingShot = null
                    saving = false
                }
                captures.finish(ticket)
                onCaptureTiming(timing)
                if (run != null) {
                    run.settled(timing.success)
                    if (lowSpace) run.stop()
                    advance(run)
                }
                if (owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    if (run == null || !timing.success) message(text)
                    else if (lowSpace) message("存储空间不足，已停止连拍")
                }
            }
        }
        val completed = AtomicBoolean()
        val io = Executor { work ->
            try { photoWriter.execute(work) }
            catch (_: java.util.concurrent.RejectedExecutionException) {
                // The analyzer can outlive the UI. Preserve the JPEG even if the IO pool refuses work.
                try { worker.execute(work) }
                catch (_: java.util.concurrent.RejectedExecutionException) { work.run() }
            }
        }
        fun fail() {
            if (completed.compareAndSet(false, true)) io.execute { finish("拍摄失败，请重试") }
        }
        fun publish(media: LiveMedia?) {
            if (!completed.compareAndSet(false, true)) {
                media?.delete()
                return
            }
            io.execute {
                var text = "保存失败，请检查存储空间"
                try {
                    timing.processing()
                    val measured = report?.copy(still = stillReading,exif = Reading.jpeg(file))
                    timing.exposureNs = measured?.still?.sensor?.ns ?: measured?.exif?.sensor?.ns
                    if (measured != null) main.execute { photoInfo.lastCapture = measured }
                    text = publishCapture(context, file, shot, hdrCapture, live, media, companion, timing, stamp) { uri ->
                        timing.published()
                        main.execute { captures.publish(ticket,Recent(uri,false).also { it.timing = timing }) }
                    }
                    val diff = measured?.warning().orEmpty()
                    if (diff.isNotBlank()) text += " · 实测偏离设置：$diff"
                } catch (failure: Throwable) {
                    failure.checkRecoverable()
                    if (file.isFile && runCatching { PendingPhotos.keep(context.noBackupFilesDir, file, shot) }.getOrDefault(false)) {
                        text = "照片已暂存，请在更多 → 待恢复照片中重试"
                    }
                } finally {
                    if (run != null) lowSpace = runCatching { staging.usableSpace < 96L*1024*1024 }.getOrDefault(true)
                    finish(text)
                }
            }
        }
        /** DNG 单独落盘，失败只提示，不影响这一张照片。 */
        fun saveRaw() {
            if (rawSettled) return
            rawSettled = true
            val source = raw ?: return
            // 拷贝几十 MB 的 DNG 放到 IO 线程，不占用姿势分析线程。
            io.execute {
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
        val segment = liveBuffer?.claim(file, ::publish, ::fail, rig.motionFormat.resolve())
        fun photoReady() {
            if (jpegSaved || completed.get()) return
            jpegSaved = true
            timing.jpeg()
            if (pendingShot == ticket) {
                handler.removeCallbacks(abandoned)
                pendingShot = null
                saving = false
                captures.enqueue(ticket,timing)
            }
            run?.jpeg()
            if (segment != null) segment.photo(true) else publish(null)
            if (run != null) advance(run)
        }
        fun failed() {
            run?.stop()
            dropRaw()
            // A late cancellation during unbind may arrive after the original has landed.
            if (jpegSaved || MotionPhoto.isCompleteJpeg(file)) {
                photoReady()
                if (rawCapture && !closed) message("RAW 写入失败，正在保存 JPEG")
            } else if (segment != null) segment.photo(false) else fail()
        }
        // CameraX 1.5.1 同时拍 RAW/JPEG 时待双文件处理完成后报告最终结果；
        // 不能仅凭回调中最后完成的格式分流，否则会漏掉另一个已经写好的文件。
        try {
            val callback = object : ImageCapture.OnImageSavedCallback {
                override fun onCaptureStarted() {
                    timing.exposure()
                    segment?.shutter()
                    if (!closed && pendingShot == ticket && (run == null || run.received == 0)) onShutter()
                }
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    if (rawCapture) saveRaw()
                    if (file.length() > 0 && (!rawCapture || MotionPhoto.isCompleteJpeg(file))) photoReady()
                    else failed()
                }
                override fun onError(exception: ImageCaptureException) = failed()
            }
            timing.requested()
            if (rawOut != null) cap.takePicture(rawOut, out, main, callback)
            else cap.takePicture(out, main, callback)
        } catch (_: Exception) { failed() }
    }

    fun close() {
        if (closed) return
        closed = true
        stopBurst()
        binding.cancel()
        handler.removeCallbacks(expireAdvice)
        handler.removeCallbacks(timeout)
        view.previewStreamState.removeObserver(stream)
        if (pendingShot != null) handler.postDelayed(abandoned,15_000)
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
        worker.execute(foodProbe::clear)
        val uses = listOfNotNull<UseCase>(preview, analysis, capture, video).toTypedArray()
        if (uses.isNotEmpty()) runCatching { provider?.unbind(*uses) }
        lut?.close()
    }
}

// Shared by all bindings. Queued work owns files, never decoded bitmaps.
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val photoWriter = Dispatchers.IO.limitedParallelism(1).asExecutor()
