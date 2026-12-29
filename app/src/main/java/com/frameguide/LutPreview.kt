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

// CameraX 在解绑后仍可归还输入 Surface。共享一个串行线程，最后一个输入归还时释放会话的 EGL 资源。
private val glHandler by lazy { Handler(HandlerThread("FrameGuide-LUT").apply { start() }.looper) }
private val glExecutor = Executor { glHandler.post(it) }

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
            var rotation = 0
            if (filters != null) request.setTransformationInfoListener(glExecutor) { rotation = it.rotationDegrees }
            val matrix = FloatArray(16)
            stream.setOnFrameAvailableListener({
                if (!stopping && !stream.isReleased) {
                    try {
                        gl.current()
                        stream.updateTexImage()
                        stream.getTransformMatrix(matrix)
                        val snapshot = grade
                        for ((output, window) in windows) gl.draw(output, window, name, matrix, snapshot, stream.timestamp)
                        if (windows.isNotEmpty()) filters?.sample(this@LutPreview) {
                            gl.thumbnail(matrix, request.resolution, front, rotation)
                        }
                    } catch (_: Exception) { fail() }
                    catch (_: OutOfMemoryError) { fail() }
                }
            }, glHandler)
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
    private fun release() = synchronized(PhotoGrade.lock) {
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

private class LutRenderer(private val video: Boolean) {
    private val display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
    private lateinit var config: EGLConfig
    private var context = EGL_NO_CONTEXT
    private var buffer = EGL_NO_SURFACE
    private val end = intArrayOf(EGL_NONE)
    private var program = 0
    private var lutTexture = 0
    private var uploaded: CubeLut? = null
    private val transform = FloatArray(16)
    private var matrix = 0
    private var amount = 0
    private var low = 0
    private var high = 0

    fun start() {
        check(display != EGL_NO_DISPLAY && eglInitialize(display, IntArray(1), 0, IntArray(1), 0))
        val configs = arrayOfNulls<EGLConfig>(1)
        val args = intArrayOf(EGL_RENDERABLE_TYPE, 0x40, EGL_SURFACE_TYPE, EGL_WINDOW_BIT or EGL_PBUFFER_BIT,
            EGL_RED_SIZE,8, EGL_GREEN_SIZE,8, EGL_BLUE_SIZE,8, EGL_ALPHA_SIZE,8) +
            if (video) intArrayOf(EGLExt.EGL_RECORDABLE_ANDROID,EGL_TRUE,EGL_NONE) else intArrayOf(EGL_NONE)
        check(eglChooseConfig(display,args,0,configs,0,1,IntArray(1),0))
        config = checkNotNull(configs[0])
        context = eglCreateContext(display,config,EGL_NO_CONTEXT,intArrayOf(EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE),0)
        check(context != EGL_NO_CONTEXT)
        val edge = if (video) FilterFrames.SIDE else 1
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
        amount = uniform("amount")
        low = uniform("low")
        high = uniform("high")
        glActiveTexture(GL_TEXTURE1)
        lutTexture = texture(GL_TEXTURE_3D)
        glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_WRAP_R,GL_CLAMP_TO_EDGE)
        check(glGetError() == GL_NO_ERROR)
    }

    fun current(window: EGLSurface = buffer) {
        check(eglMakeCurrent(display,window,window,context))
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
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_EXTERNAL_OES,name)
        val cube = grade.lut
        if (uploaded !== cube) {
            glActiveTexture(GL_TEXTURE1)
            glBindTexture(GL_TEXTURE_3D,lutTexture)
            val pixels = ByteBuffer.allocateDirect(cube.data.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            pixels.put(cube.data).rewind()
            glTexImage3D(GL_TEXTURE_3D,0,GL_RGBA16F,cube.size,cube.size,cube.size,0,GL_RGBA,GL_FLOAT,pixels)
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

    // 复用相机外部纹理。只在色彩条可见时读回中心方块，不读录制窗口，不叠加当前滤镜。
    private val thumb by lazy { ByteBuffer.allocateDirect(FilterFrames.SIDE * FilterFrames.SIDE * 4) }
    fun thumbnail(camera: FloatArray, size: android.util.Size, front: Boolean, rotation: Int): IntArray {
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
        glDrawArrays(GL_TRIANGLES,0,3)
        thumb.rewind()
        glReadPixels(0,0,edge,edge,GL_RGBA,GL_UNSIGNED_BYTE,thumb)
        check(glGetError() == GL_NO_ERROR)
        val bitmap = android.graphics.Bitmap.createBitmap(edge, edge, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            thumb.rewind()
            bitmap.copyPixelsFromBuffer(thumb)
            return FilterFrames.center(bitmap, front, rotation, flipY = true)
        } finally { bitmap.recycle() }
    }

    fun destroy(window: EGLSurface) {
        eglMakeCurrent(display,buffer,buffer,context)
        eglDestroySurface(display,window)
    }

    fun close() {
        if (display == EGL_NO_DISPLAY) return
        if (eglGetCurrentContext() == context) eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT)
        if (buffer != EGL_NO_SURFACE) eglDestroySurface(display,buffer)
        if (context != EGL_NO_CONTEXT) eglDestroyContext(display,context)
        eglTerminate(display)
        uploaded = null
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
in vec2 uv;
out vec4 color;
void main() {
    vec3 rgb = texture(cameraImage, uv).rgb;
    vec3 p = clamp((rgb - low) / (high - low), 0.0, 1.0);
    float n = float(textureSize(lut, 0).x);
    vec3 mapped = texture(lut, (p * (n - 1.0) + 0.5) / n).rgb;
    color = vec4(mix(rgb, clamp(mapped, 0.0, 1.0), amount), 1.0);
}"""
    }
}
