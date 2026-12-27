package com.frameguide

import android.app.KeyguardManager
import android.content.ContentValues
import android.os.PowerManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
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
    private val onAlignment: (Alignment?) -> Unit,
    private val onTiming: (Long, Boolean) -> Unit,
    private val onPose: (List<Joint>) -> Unit,
    private val onStatus: (ready: Boolean, error: String) -> Unit,
    private val message: (String) -> Unit
) {
    private val main = view.context.mainExecutor
    private val handler = Handler(Looper.getMainLooper())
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

    fun lockBackground(lock: Boolean) {
        val old = tracker
        tracker = if (lock && !closed) SceneTracker(front) else null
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
                    onStatus(false, "无法连接相机，请检查权限后重试")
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
        analysis.setAnalyzer(worker, PoseAnalyzer(
            detect = { proxy ->
                reader.detectFrame(proxy, width, height, front) { image, joints ->
                    match = tracker?.let { it to it.analyze(image, joints) }
                }
            },
            onFrame = { frame ->
                val result = match
                match = null
                main.execute { deliver(frame, result) }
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
        val group = UseCaseGroup.Builder()
            .setViewPort(checkNotNull(view.viewPort))
            .addUseCase(preview).addUseCase(analysis).addUseCase(capture)
            .build()
        val camera = cameraProvider.bindToLifecycle(owner, selector, group)
        states = camera.cameraInfo.cameraState
        states?.observe(owner, observer)
    }

    private fun deliver(frame: FrameResult, match: Pair<SceneTracker, Alignment>?) {
        val now = SystemClock.elapsedRealtime()
        if (closed || !ready) return
        val accepted = gate.accept(frame, now)
        onTiming(now-frame.startedMs, accepted)
        if (!accepted) return
        if (match != null && match.first === tracker) onAlignment(match.second)
        handler.removeCallbacks(clearPose)
        onPose(frame.joints)
        if (frame.joints.isNotEmpty() || match != null) {
            handler.postDelayed(clearPose, FRAME_LIFETIME_MS - (now - frame.startedMs))
        }
    }

    fun takePicture() {
        if (closed || !ready || saving) return
        if (!view.context.getSystemService(PowerManager::class.java).isInteractive ||
            view.context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "FrameGuide_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FrameGuide")
        }
        val out = ImageCapture.OutputFileOptions.Builder(
            view.context.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).setMetadata(ImageCapture.Metadata().apply { isReversedHorizontal = front }).build()
        saving = true
        try {
            capture.takePicture(out, main, object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    saving = false
                    if (!closed) message("已保存至相册 FrameGuide")
                }
                override fun onError(exception: ImageCaptureException) {
                    saving = false
                    if (!closed) message("保存失败，请检查存储空间")
                }
            })
        } catch (_: Exception) {
            saving = false
            message("相机尚未就绪")
        }
    }

    fun close() {
        if (closed) return
        closed = true
        val old = tracker
        tracker = null
        old?.let { worker.execute(it::close) }
        handler.removeCallbacks(clearPose)
        states?.removeObserver(observer)
        analysis.clearAnalyzer()
        provider?.unbind(preview, analysis, capture)
    }
}
