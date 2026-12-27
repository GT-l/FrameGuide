package com.frameguide

import android.app.KeyguardManager
import android.content.ContentValues
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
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

/** 视频使用独立绑定，不占用拍照和姿态分析的输出流。全程不打开麦克风。 */
internal class VideoSession(
    private val owner: LifecycleOwner,
    private val view: PreviewView,
    private val front: Boolean,
    grade: Grade?,
    private val zoom: CameraZoom
) {
    private var detachZoom: (() -> Unit)? = null
    private val app = view.context.applicationContext
    private val main = app.mainExecutor
    private val handler = Handler(Looper.getMainLooper())
    private val preview = Preview.Builder().build()
    private val recorder = Recorder.Builder()
        .setQualitySelector(QualitySelector.fromOrderedList(listOf(Quality.HD,Quality.FHD),
            FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)))
        .build()
    private val capture = VideoCapture.Builder(recorder)
        .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY).build()
    private val effect = grade?.let {
        LutPreview(it,video = true) { main.execute { fail("调色视频不可用，请切换原色重试") } }
    }
    private var provider: ProcessCameraProvider? = null
    private var cameraState: LiveData<CameraState>? = null
    private var active: Recording? = null
    private var closed = false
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

    fun bind() {
        handler.postDelayed(timeout,12_000)
        val future = try { ProcessCameraProvider.getInstance(app) }
        catch (_: Exception) { fail("无法连接相机，请重试"); return }
        future.addListener({
            if (!closed) view.doOnLayout {
                if (!closed) try {
                    val source = future.get()
                    provider = source
                    val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                    val rotation = view.display.rotation
                    preview.targetRotation = rotation
                    capture.targetRotation = rotation
                    preview.setSurfaceProvider(view.surfaceProvider)
                    val group = UseCaseGroup.Builder()
                        .setViewPort(checkNotNull(view.viewPort))
                        .addUseCase(preview).addUseCase(capture)
                        .apply { effect?.let { addEffect(it.effect) } }.build()
                    val bound = source.bindToLifecycle(owner,selector,group)
                    detachZoom = zoom.bind(bound,main)
                    cameraState = bound.cameraInfo.cameraState
                    view.previewStreamState.observe(owner,stream)
                    cameraState?.observe(owner,camera)
                } catch (_: Exception) {
                    fail(if (effect == null) "此镜头暂不支持录像，请换镜头重试"
                        else "此镜头无法绑定调色，请切换原色重试")
                }
            }
        },main)
    }

    fun start() {
        if (!ready || !app.getSystemService(PowerManager::class.java).isInteractive ||
            app.getSystemService(KeyguardManager::class.java).isKeyguardLocked || !clip.begin()) return
        try {
            val output = MediaStoreOutputOptions.Builder(app.contentResolver,MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                .setContentValues(videoValues(System.currentTimeMillis())).build()
            handler.postDelayed(startTimeout,10_000)
            active = recorder.prepareRecording(app,output).start(main) { event ->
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
        provider?.unbind(preview,capture)
        effect?.close()
    }
}
