package com.frameguide

import android.graphics.SurfaceTexture
import android.opengl.EGL14.*
import android.opengl.EGLExt
import android.opengl.EGLConfig
import android.opengl.EGLSurface
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES30.*
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// CameraX 在解绑后仍可归还输入 Surface。共享一个串行线程，最后一个输入归还时释放会话的 EGL 资源。
private val glHandler by lazy { Handler(HandlerThread("FrameGuide-LUT").apply { start() }.looper) }
private val glExecutor = Executor { glHandler.post(it) }
// 回调只负责唤醒 GL；即使 GPU 或编码器暂时较慢，也只有一帧渲染任务等待。
private val frameHandler by lazy { Handler(HandlerThread("FrameGuide-LUT-Frames").apply { start() }.looper) }

internal class LutPreview(initial: Grade, private val video: Boolean = false,
    private val filters: FilterFrames? = null, private val front: Boolean = false,
    private val unavailable: () -> Unit) : SurfaceProcessor {
    @Volatile var grade = initial
    private val targets = if (video) CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE else CameraEffect.PREVIEW
    val effect = object : CameraEffect(targets, glExecutor, this@LutPreview, { fail() }) {}
    private var stopping = false
    private var inputs = 0
    private var renderer: LutRenderer? = null
    private val windows = mutableMapOf<SurfaceOutput,EGLSurface>()

    private fun gpu() = renderer ?: LutRenderer(video).also { renderer = it; it.start() }
    private fun fail() {
        if (stopping) return
        release()
        unavailable()
    }

    override fun onInputSurface(request: SurfaceRequest) {
        if (stopping) { request.willNotProvideSurface(); return }
        var texture: SurfaceTexture? = null
        var surface: Surface? = null
        var name = 0
        try {
            val gl = gpu()
            name = gl.input()
            val stream = SurfaceTexture(name)
            texture = stream
            stream.setDefaultBufferSize(request.resolution.width, request.resolution.height)
            val input = Surface(stream)
            surface = input
            val rotation = AtomicInteger(-1)
            if (filters != null) request.setTransformationInfoListener(glExecutor) { rotation.set(it.rotationDegrees) }
            val matrix = FloatArray(16)
            val queued = AtomicBoolean(false)
            var lastTimestamp = Long.MIN_VALUE
            val render = Runnable {
                queued.set(false)
                if (!stopping && !stream.isReleased) {
                    try {
                        gl.currentForInput()
                        stream.updateTexImage()
                        val timestamp = stream.timestamp
                        if (timestamp <= lastTimestamp) return@Runnable
                        lastTimestamp = timestamp
                        stream.getTransformMatrix(matrix)
                        val snapshot = grade
                        for ((output, window) in windows) gl.draw(output, window, name, matrix, snapshot, timestamp)
                        if (windows.isNotEmpty()) filters?.sample(this@LutPreview) {
                            // 小窗只是可选辅助，读回失败不能中断主取景/录像。
                            val degrees = rotation.get()
                            if (degrees < 0) null else gl.thumbnail(name, matrix, request.resolution, front, degrees)
                        }
                    } catch (_: Exception) { fail() }
                    catch (_: OutOfMemoryError) { fail() }
                }
            }
            stream.setOnFrameAvailableListener({
                if (queued.compareAndSet(false, true)) {
                    if (!glHandler.post(render)) queued.set(false)
                }
            }, frameHandler)
            inputs++
            try {
                request.provideSurface(input, glExecutor) {
                    stream.setOnFrameAvailableListener(null)
                    input.release()
                    stream.release()
                    runCatching { gl.deleteInput(name) }
                    inputs--
                    finishIfIdle()
                }
            } catch (e: Exception) { inputs--; throw e }
        } catch (_: Exception) {
            surface?.release()
            texture?.release()
            if (name != 0) runCatching { renderer?.deleteInput(name) }
            request.willNotProvideSurface()
            fail()
        }
    }

    override fun onOutputSurface(output: SurfaceOutput) {
        if (stopping) { output.close(); return }
        try {
            val gl = gpu()
            val surface = output.getSurface(glExecutor) { remove(output) }
            windows[output] = gl.window(surface)
        } catch (_: Exception) {
            output.close()
            fail()
        }
    }

    private fun remove(output: SurfaceOutput) {
        val window = windows.remove(output) ?: return
        try { renderer?.destroy(window) } finally { output.close() }
    }

    fun close() { glExecutor.execute { release() } }
    private fun release() {
        stopping = true
        windows.keys.toList().forEach(::remove)
        finishIfIdle()
    }
    private fun finishIfIdle() {
        if (stopping && inputs == 0) {
            renderer?.close()
            renderer = null
        }
    }
}

/** 临时 fence 错误先重建一次 PBO；连续失败才转到每秒最多四次的同步读回。 */
internal class ThumbnailReadback {
    private var failures = 0
    private var retryAt = 0L
    val async get() = failures < 2
    fun success() { failures = 0 }
    fun failed(now: Long) { failures++; retryAt = now + 250L }
    fun allowed(now: Long): Boolean {
        if (now < retryAt) return false
        if (!async) retryAt = now + 250L
        return true
    }
}

private class LutRenderer(private val video: Boolean) {
    private var display = EGL_NO_DISPLAY
    private lateinit var config: EGLConfig
    private var context = EGL_NO_CONTEXT
    private var buffer = EGL_NO_SURFACE
    private val end = intArrayOf(EGL_NONE)
    private var program = 0
    private var lutTexture = 0
    private var uploaded: CubeLut? = null
    private var uploadBuffer: ByteBuffer? = null
    private val transform = FloatArray(16)
    private var matrix = 0
    private var light = 0
    private var chroma = 0
    private var amount = 0
    private var low = 0
    private var high = 0

    fun start() {
        display = lutDisplays.acquire()
        val configs = arrayOfNulls<EGLConfig>(1)
        val args = intArrayOf(EGL_RENDERABLE_TYPE, 0x40, EGL_SURFACE_TYPE, EGL_WINDOW_BIT or EGL_PBUFFER_BIT,
            EGL_RED_SIZE,8, EGL_GREEN_SIZE,8, EGL_BLUE_SIZE,8, EGL_ALPHA_SIZE,8) +
            if (video) intArrayOf(EGLExt.EGL_RECORDABLE_ANDROID,EGL_TRUE,EGL_NONE) else intArrayOf(EGL_NONE)
        check(eglChooseConfig(display,args,0,configs,0,1,IntArray(1),0))
        config = checkNotNull(configs[0])
        context = eglCreateContext(display,config,EGL_NO_CONTEXT,intArrayOf(EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE),0)
        check(context != EGL_NO_CONTEXT)
        // 拍照与录像共用这张离屏小窗缓冲；未订阅时不绘制、不读回。
        val edge = FilterFrames.SIDE
        buffer = eglCreatePbufferSurface(display,config,intArrayOf(EGL_WIDTH,edge,EGL_HEIGHT,edge,EGL_NONE),0)
        check(buffer != EGL_NO_SURFACE)
        current()
        program = glCreateProgram()
        for ((type, code) in listOf(GL_VERTEX_SHADER to VERTEX, GL_FRAGMENT_SHADER to FRAGMENT)) {
            val shader = glCreateShader(type)
            glShaderSource(shader, code)
            glCompileShader(shader)
            val ok = IntArray(1)
            glGetShaderiv(shader, GL_COMPILE_STATUS, ok, 0)
            check(ok[0] == GL_TRUE) { glGetShaderInfoLog(shader) }
            glAttachShader(program,shader)
            glDeleteShader(shader)
        }
        glLinkProgram(program)
        val ok = IntArray(1)
        glGetProgramiv(program, GL_LINK_STATUS, ok, 0)
        check(ok[0] == GL_TRUE) { glGetProgramInfoLog(program) }
        glUseProgram(program)
        fun uniform(key: String) = glGetUniformLocation(program,key).also { check(it >= 0) }
        glUniform1i(uniform("cameraImage"),0)
        glUniform1i(uniform("lut"),1)
        matrix = uniform("matrix")
        light = uniform("light")
        chroma = uniform("chroma")
        amount = uniform("amount")
        low = uniform("low")
        high = uniform("high")
        glActiveTexture(GL_TEXTURE1)
        lutTexture = texture(GL_TEXTURE_3D)
        glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_WRAP_R,GL_CLAMP_TO_EDGE)
        // 即使原色分支不采样 3D LUT，也提供完整纹理，兼容对 sampler 完整性做预校验的驱动。
        val identity = ByteBuffer.allocateDirect(2*2*2*4*4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (b in 0..1) for (g in 0..1) for (r in 0..1) {
            identity.put(r.toFloat()).put(g.toFloat()).put(b.toFloat()).put(1f)
        }
        identity.rewind()
        glTexImage3D(GL_TEXTURE_3D,0,GL_RGBA16F,2,2,2,0,GL_RGBA,GL_FLOAT,identity)
        glUniform3fv(low,1,floatArrayOf(0f,0f,0f),0)
        glUniform3fv(high,1,floatArrayOf(1f,1f,1f),0)
        glActiveTexture(GL_TEXTURE0)
        check(glGetError() == GL_NO_ERROR)
    }

    fun current(window: EGLSurface = buffer) {
        if (eglGetCurrentContext() != context || eglGetCurrentSurface(EGL_DRAW) != window ||
            eglGetCurrentSurface(EGL_READ) != window) check(eglMakeCurrent(display,window,window,context))
    }

    fun currentForInput() {
        // 上一帧仍绑定同一会话的输出窗口时，更新 OES 纹理不必先来回切换 pbuffer。
        if (eglGetCurrentContext() != context || eglGetCurrentSurface(EGL_DRAW) == EGL_NO_SURFACE) current()
    }

    private fun texture(target: Int): Int {
        val names = IntArray(1)
        glGenTextures(1,names,0)
        glBindTexture(target,names[0])
        glTexParameteri(target,GL_TEXTURE_MIN_FILTER,GL_LINEAR)
        glTexParameteri(target,GL_TEXTURE_MAG_FILTER,GL_LINEAR)
        glTexParameteri(target,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE)
        glTexParameteri(target,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE)
        return names[0]
    }

    fun input(): Int {
        current()
        glActiveTexture(GL_TEXTURE0)
        return texture(GL_TEXTURE_EXTERNAL_OES)
    }

    fun deleteInput(name: Int) {
        current()
        glDeleteTextures(1,intArrayOf(name),0)
    }

    fun window(surface: Surface): EGLSurface =
        eglCreateWindowSurface(display,config,surface,end,0).also { check(it != EGL_NO_SURFACE) }

    fun draw(output: SurfaceOutput, window: EGLSurface, name: Int, camera: FloatArray, grade: Grade, timestamp: Long) {
        current(window)
        output.updateTransformMatrix(transform,camera)
        glViewport(0,0,output.size.width,output.size.height)
        glUniformMatrix4fv(matrix,1,false,transform,0)
        glUniform1f(amount,grade.strength)
        grade.tone.upload(light,chroma)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_EXTERNAL_OES,name)
        val cube = grade.lut
        // 原色走同一条 GPU 渲染路径，不做 LUT 查表或重复上传。
        if (grade.strength > 0f && uploaded !== cube) {
            glActiveTexture(GL_TEXTURE1)
            glBindTexture(GL_TEXTURE_3D,lutTexture)
            val required = cube.data.size * 4
            val storage = uploadBuffer?.takeIf { it.capacity() >= required }
                ?: ByteBuffer.allocateDirect(required).order(ByteOrder.nativeOrder()).also { uploadBuffer = it }
            val pixels = storage.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer()
            pixels.put(cube.data).rewind()
            if (uploaded?.size == cube.size) {
                glTexSubImage3D(GL_TEXTURE_3D,0,0,0,0,cube.size,cube.size,cube.size,GL_RGBA,GL_FLOAT,pixels)
            } else {
                glTexImage3D(GL_TEXTURE_3D,0,GL_RGBA16F,cube.size,cube.size,cube.size,0,GL_RGBA,GL_FLOAT,pixels)
            }
            glUniform3fv(low,1,cube.min,0)
            glUniform3fv(high,1,cube.max,0)
            uploaded = cube
            glActiveTexture(GL_TEXTURE0)
        }
        glDrawArrays(GL_TRIANGLES,0,3)
        // 先传递相机帧的纳秒时间戳，避免用绘制完成时间作为编码时钟。
        if (video) check(EGLExt.eglPresentationTimeANDROID(display,window,timestamp))
        check(glGetError() == GL_NO_ERROR && eglSwapBuffers(display,window))
    }

    // PBO + fence：先让 GPU 异步读回，后续采样只检查已完成的缓冲。最多一张待处理，
    // 不等待 GPU、不排队截帧。驱动不支持时降级为限频同步路径；小窗失败不影响主取景。
    private data class PendingThumbnail(val fence: Long, val front: Boolean, val rotation: Int, val started: Long)
    private val thumbBytes = FilterFrames.SIDE * FilterFrames.SIDE * 4
    private var thumbPbo = 0
    private var pendingThumb: PendingThumbnail? = null
    private val readback = ThumbnailReadback()
    private var thumbnailEnabled = true
    private val syncThumb by lazy { ByteBuffer.allocateDirect(thumbBytes) }

    private fun drawThumbnail(name: Int, camera: FloatArray, size: android.util.Size) {
        current()
        val edge = FilterFrames.SIDE
        val short = minOf(size.width, size.height).toFloat()
        val sx = short / size.width
        val sy = short / size.height
        camera.copyInto(transform)
        android.opengl.Matrix.translateM(transform, 0, (1-sx)/2, (1-sy)/2, 0f)
        android.opengl.Matrix.scaleM(transform, 0, sx, sy, 1f)
        glViewport(0,0,edge,edge)
        glUniformMatrix4fv(matrix,1,false,transform,0)
        glUniform1f(amount,0f)
        neutralTone.upload(light,chroma)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_EXTERNAL_OES,name)
        glDrawArrays(GL_TRIANGLES,0,3)
    }

    private fun ensurePbo() {
        if (thumbPbo != 0) return
        val names = IntArray(1)
        glGenBuffers(1,names,0)
        thumbPbo = names[0]
        check(thumbPbo != 0)
        glBindBuffer(GL_PIXEL_PACK_BUFFER,thumbPbo)
        glBufferData(GL_PIXEL_PACK_BUFFER,thumbBytes,null,GL_STREAM_READ)
        check(glGetError() == GL_NO_ERROR)
    }

    private fun pollThumb(rotation: Int, now: Long): IntArray? {
        val waiting = pendingThumb ?: return null
        when (glClientWaitSync(waiting.fence,0,0)) {
            GL_TIMEOUT_EXPIRED -> {
                check(now - waiting.started < 500L) { "thumbnail fence stalled" }
                return null
            }
            GL_ALREADY_SIGNALED, GL_CONDITION_SATISFIED -> Unit
            else -> error("thumbnail fence failed")
        }
        if (waiting.rotation != rotation) {
            glDeleteSync(waiting.fence)
            pendingThumb = null
            return null
        }
        glBindBuffer(GL_PIXEL_PACK_BUFFER,thumbPbo)
        val bytes = glMapBufferRange(GL_PIXEL_PACK_BUFFER,0,thumbBytes,GL_MAP_READ_BIT) as? ByteBuffer
            ?: error("thumbnail buffer unavailable")
        return try {
            FilterFrames.fromRgba(bytes, waiting.front, waiting.rotation)
        } finally {
            val valid = glUnmapBuffer(GL_PIXEL_PACK_BUFFER)
            glDeleteSync(waiting.fence)
            pendingThumb = null
            check(valid)
            readback.success()
        }
    }

    private fun clearThumb() {
        pendingThumb?.let { glDeleteSync(it.fence) }
        pendingThumb = null
        glBindBuffer(GL_PIXEL_PACK_BUFFER,0)
        if (thumbPbo != 0) glDeleteBuffers(1,intArrayOf(thumbPbo),0)
        thumbPbo = 0
    }

    fun thumbnail(name: Int, camera: FloatArray, size: android.util.Size, front: Boolean, rotation: Int): IntArray? {
        if (!thumbnailEnabled) return null
        val now = android.os.SystemClock.elapsedRealtime()
        if (!readback.allowed(now)) return null
        current()
        try {
            if (readback.async) {
                val pixels = pollThumb(rotation,now)
                if (pendingThumb != null) return null // GPU 忙，丢掉当前帧而不是等它
                ensurePbo()
                drawThumbnail(name,camera,size)
                glBindBuffer(GL_PIXEL_PACK_BUFFER,thumbPbo)
                glReadPixels(0,0,FilterFrames.SIDE,FilterFrames.SIDE,GL_RGBA,GL_UNSIGNED_BYTE,0)
                check(glGetError() == GL_NO_ERROR)
                val fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0)
                check(fence != 0L)
                pendingThumb = PendingThumbnail(fence,front,rotation,now)
                glFlush()
                return pixels
            }
            drawThumbnail(name,camera,size)
            syncThumb.rewind()
            glReadPixels(0,0,FilterFrames.SIDE,FilterFrames.SIDE,GL_RGBA,GL_UNSIGNED_BYTE,syncThumb)
            check(glGetError() == GL_NO_ERROR)
            return FilterFrames.fromRgba(syncThumb,front,rotation)
        } catch (_: Exception) {
            if (readback.async) {
                clearThumb()
                readback.failed(now)
            } else thumbnailEnabled = false
            return null
        } catch (_: OutOfMemoryError) {
            thumbnailEnabled = false
            clearThumb()
            return null
        } finally {
            glBindBuffer(GL_PIXEL_PACK_BUFFER,0)
            // 把可选小窗的 GL 错误留在它的边界内，下帧主画面独立渲染。
            for (i in 0 until 8) if (glGetError() == GL_NO_ERROR) break
        }
    }

    fun destroy(window: EGLSurface) {
        eglMakeCurrent(display,buffer,buffer,context)
        eglDestroySurface(display,window)
    }

    fun close() {
        if (display == EGL_NO_DISPLAY) return
        try {
            if (context != EGL_NO_CONTEXT && eglGetCurrentContext() == context) {
                if (buffer != EGL_NO_SURFACE) runCatching { current(); clearThumb() }
                eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT)
            }
            if (buffer != EGL_NO_SURFACE) eglDestroySurface(display,buffer)
            if (context != EGL_NO_CONTEXT) eglDestroyContext(display,context)
        } finally {
            lutDisplays.release(display)
            display = EGL_NO_DISPLAY
            uploaded = null
            uploadBuffer = null
        }
    }

    companion object {
        const val VERTEX = """#version 300 es
uniform mat4 matrix;
out vec2 uv;
void main() {
    vec2 p = vec2(gl_VertexID == 1 ? 2.0 : 0.0, gl_VertexID == 2 ? 2.0 : 0.0);
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
    uv = (matrix * vec4(p, 0.0, 1.0)).xy;
}"""
        const val FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform highp samplerExternalOES cameraImage;
uniform highp sampler3D lut;
uniform vec3 low;
uniform vec3 high;
uniform float amount;
$GRADE_GLSL
in vec2 uv;
out vec4 color;
void main() {
    vec3 rgb = texture(cameraImage, uv).rgb;
    if (amount <= 0.0) {
        color = vec4(finishGrade(rgb), 1.0);
        return;
    }
    vec3 p = clamp((rgb - low) / (high - low), 0.0, 1.0);
    float n = float(textureSize(lut, 0).x);
    vec3 mapped = texture(lut, (p * (n - 1.0) + 0.5) / n).rgb;
    color = vec4(finishGrade(mix(rgb, clamp(mapped, 0.0, 1.0), amount)), 1.0);
}"""
    }
}
