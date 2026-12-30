package com.frameguide

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLDisplay
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 预览和成片各有独立的 EGL 上下文。只有最后一个使用者才终止默认显示。 */
internal class DisplayPool<T : Any>(private val initialize: () -> T, private val terminate: (T) -> Unit) {
    private var display: T? = null
    private var users = 0

    @Synchronized fun acquire(): T {
        val value = display ?: initialize().also { display = it }
        users++
        return value
    }

    @Synchronized fun release(value: T) {
        check(value === display && users > 0)
        if (--users == 0) {
            display = null
            terminate(value)
        }
    }
}

internal val lutDisplays = DisplayPool<EGLDisplay>({
    val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    val version = IntArray(2)
    check(display != EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(display, version, 0, version, 1))
    display
}, { EGL14.eglTerminate(it) })

/** 与预览共用的 3D LUT 着色器，在离屏 GL 上处理整张照片。失败时返回 null，由调用方回退到 CPU。 */
internal object PhotoGrade {
    // 只串行化整图调色以限制内存占用，预览和录像的 GL 线程不持有此锁。
    private val lock = Any()

    // 避免高像素原图同时分配两个纹理、全尺寸读回和第二张位图。
    fun withinBudget(w: Int, h: Int) = w in 1..4096 && h in 1..4096 && w.toLong()*h <= 4_194_304

    fun render(image: Bitmap, grade: Grade, sample: () -> Unit = {}): Bitmap? = synchronized(lock) {
        val w = image.width
        val h = image.height
        if (!withinBudget(w,h) || !grade.active) return null
        var display = EGL14.EGL_NO_DISPLAY
        var context = EGL14.EGL_NO_CONTEXT
        var surface = EGL14.EGL_NO_SURFACE
        val textures = IntArray(3)
        val buffers = IntArray(1)
        var program = 0
        try {
            // 离屏调色由 IO 线程调用，不能覆盖调用者已有的 EGL 上下文。
            if (EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT) return null
            display = lutDisplays.acquire()
            val configs = arrayOfNulls<EGLConfig>(1)
            val attributes = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE
            )
            if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, IntArray(1), 0)) return null
            val config = configs[0] ?: return null
            context = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0
            )
            if (context == EGL14.EGL_NO_CONTEXT) return null
            surface = EGL14.eglCreatePbufferSurface(
                display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
            )
            if (surface == EGL14.EGL_NO_SURFACE) return null
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return null

            val limit = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, limit, 0)
            if (limit[0] < maxOf(w, h)) return null

            program = GLES30.glCreateProgram()
            for ((type, code) in listOf(GLES30.GL_VERTEX_SHADER to VERTEX, GLES30.GL_FRAGMENT_SHADER to FRAGMENT)) {
                val shader = GLES30.glCreateShader(type)
                GLES30.glShaderSource(shader, code)
                GLES30.glCompileShader(shader)
                val ok = IntArray(1)
                GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
                if (ok[0] != GLES30.GL_TRUE) return null
                GLES30.glAttachShader(program, shader)
                GLES30.glDeleteShader(shader)
            }
            GLES30.glLinkProgram(program)
            val linked = IntArray(1)
            GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linked, 0)
            if (linked[0] != GLES30.GL_TRUE) return null
            GLES30.glUseProgram(program)
            fun uniform(name: String) = GLES30.glGetUniformLocation(program, name)
            GLES30.glUniform1i(uniform("photo"), 0)
            GLES30.glUniform1i(uniform("lut"), 1)
            grade.tone.upload(uniform("light"),uniform("chroma"))
            val cube = grade.lut
            GLES30.glUniform3fv(uniform("low"), 1, cube.min, 0)
            GLES30.glUniform3fv(uniform("high"), 1, cube.max, 0)
            GLES30.glUniform1f(uniform("amount"), grade.strength)

            GLES30.glGenTextures(3, textures, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[0])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, image, 0)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, textures[1])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
            val pixels = ByteBuffer.allocateDirect(cube.data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            pixels.put(cube.data).rewind()
            GLES30.glTexImage3D(
                GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA16F, cube.size, cube.size, cube.size, 0,
                GLES30.GL_RGBA, GLES30.GL_FLOAT, pixels
            )

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[2])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )
            GLES30.glGenFramebuffers(1, buffers, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, buffers[0])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, textures[2], 0
            )
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) return null

            GLES30.glViewport(0, 0, w, h)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            if (GLES30.glGetError() != GLES30.GL_NO_ERROR) return null

            val out = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, out)
            if (GLES30.glGetError() != GLES30.GL_NO_ERROR) return null
            out.rewind()
            // Android ARGB_8888 位图的原始字节序为 RGBA，与 GL_RGBA 读回一致。
            val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            result.copyPixelsFromBuffer(out)
            sample()
            result
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        } finally {
            if (display != EGL14.EGL_NO_DISPLAY) try {
                if (textures.any { it != 0 }) GLES30.glDeleteTextures(3, textures, 0)
                if (buffers[0] != 0) GLES30.glDeleteFramebuffers(1, buffers, 0)
                if (program != 0) GLES30.glDeleteProgram(program)
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            } finally {
                lutDisplays.release(display)
            }
        }
    }

    private const val VERTEX = """#version 300 es
out vec2 uv;
void main() {
    vec2 p = vec2(gl_VertexID == 1 ? 2.0 : 0.0, gl_VertexID == 2 ? 2.0 : 0.0);
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
    uv = p;
}"""

    private const val FRAGMENT = """#version 300 es
precision highp float;
uniform highp sampler2D photo;
uniform highp sampler3D lut;
uniform vec3 low;
uniform vec3 high;
uniform float amount;
$GRADE_GLSL
in vec2 uv;
out vec4 color;
void main() {
    vec3 rgb = texture(photo, uv).rgb;
    vec3 p = clamp((rgb - low) / (high - low), 0.0, 1.0);
    float n = float(textureSize(lut, 0).x);
    vec3 mapped = texture(lut, (p * (n - 1.0) + 0.5) / n).rgb;
    vec3 graded = mix(rgb, clamp(mapped, 0.0, 1.0), amount);
    color = vec4(finishGrade(graded), 1.0);
}"""
}
