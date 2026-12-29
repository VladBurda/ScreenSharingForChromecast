package io.github.vladburda.chromecastshare

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.util.Size
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/** Copies the latest picture that arrived on `input` to `output`. Use it from one thread only. */
class FramePainter(output: Surface, private val size: Size) {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val context: android.opengl.EGLContext
    private val surface: android.opengl.EGLSurface
    private val texture: SurfaceTexture
    private val fresh = AtomicBoolean(false)
    private val matrix = FloatArray(16)
    private val matrixLocation: Int
    private var painted = false

    // OpenGL keeps only the address. As a local variable the memory would be freed while in use.
    private val corners =
        ByteBuffer.allocateDirect(CORNERS.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    /** Whatever is drawn here appears in the next painted frame. */
    val input: Surface

    init {
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "No EGL display" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val wanted = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val found = IntArray(1)
        check(EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, found, 0) && found[0] > 0) {
            "No EGL configuration for video"
        }
        context = EGL14.eglCreateContext(
            display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        surface = EGL14.eglCreateWindowSurface(display, configs[0], output, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "No OpenGL context" }

        val program = GLES20.glCreateProgram()
        for ((type, source) in listOf(GLES20.GL_VERTEX_SHADER to VERTEX, GLES20.GL_FRAGMENT_SHADER to FRAGMENT)) {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            GLES20.glAttachShader(program, shader)
        }
        GLES20.glLinkProgram(program)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        check(linked[0] != 0) { "Shader: ${GLES20.glGetProgramInfoLog(program)}" }
        GLES20.glUseProgram(program)
        matrixLocation = GLES20.glGetUniformLocation(program, "matrix")

        corners.put(CORNERS).position(0)
        val position = GLES20.glGetAttribLocation(program, "position")
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, corners)
        GLES20.glViewport(0, 0, size.width, size.height)

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[0])
        for (filter in listOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) {
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, filter, GLES20.GL_LINEAR)
        }
        for (wrap in listOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) {
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, wrap, GLES20.GL_CLAMP_TO_EDGE)
        }
        texture = SurfaceTexture(textures[0])
        texture.setDefaultBufferSize(size.width, size.height)
        texture.setOnFrameAvailableListener { fresh.set(true) }
        input = Surface(texture)
    }

    fun paint(timeNs: Long) {
        if (fresh.getAndSet(false)) {
            texture.updateTexImage()
            texture.getTransformMatrix(matrix)
            painted = true
        }
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (painted) {
            GLES20.glUniformMatrix4fv(matrixLocation, 1, false, matrix, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
        EGLExt.eglPresentationTimeANDROID(display, surface, timeNs)
        check(EGL14.eglSwapBuffers(display, surface)) { "The encoder took no picture" }
    }

    fun release() {
        input.release()
        texture.release()
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, surface)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }

    private companion object {
        val CORNERS = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)

        const val VERTEX = """
            attribute vec4 position;
            uniform mat4 matrix;
            varying vec2 point;
            void main() {
                gl_Position = position;
                point = (matrix * vec4(position.xy * 0.5 + 0.5, 0.0, 1.0)).xy;
            }
        """

        const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES picture;
            varying vec2 point;
            void main() {
                gl_FragColor = texture2D(picture, point);
            }
        """
    }
}
