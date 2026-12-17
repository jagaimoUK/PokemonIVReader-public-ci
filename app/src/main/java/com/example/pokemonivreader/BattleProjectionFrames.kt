package com.example.pokemonivreader

import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.Looper
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One explicitly consented MediaProjection virtual display, two consumers
 * downstream of the same SurfaceTexture. Construction, callbacks and close
 * must use the same dedicated GL handler. Caller owns projection and encoder.
 */
internal class BattleProjectionFrames(
    private val handler: Handler,
    encoderInput: Surface,
    private val width: Int,
    private val height: Int,
    private val analysisWidth: Int,
    private val analysisHeight: Int,
    private val onPresented: (Long) -> Unit,
    private val analysis: (Long, ByteBuffer) -> Unit,
    private val onFailure: (Exception) -> Unit,
) : AutoCloseable {
    private val eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var eglContext = EGL14.EGL_NO_CONTEXT
    private var encoderWindow = EGL14.EGL_NO_SURFACE
    private var analysisWindow = EGL14.EGL_NO_SURFACE
    private var texture = 0
    private var program = 0
    private var source: SurfaceTexture? = null
    private var captureSurface: Surface? = null
    private var inputDisplay: VirtualDisplay? = null
    private var ended = false
    private var attemptedAttach = false
    private var lastPtsNs = -1L
    private var lastAnalysisNs = -1L
    private val matrix = FloatArray(16)
    private val rgba = ByteBuffer.allocateDirect(analysisWidth * analysisHeight * 4)
    private val vertices = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder())
        .asFloatBuffer().put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f))

    init {
        requireOwner()
        require(width > 0 && height > width && analysisWidth in 1..360 && analysisHeight in 1..1280)
        try {
            check(eglDisplay != EGL14.EGL_NO_DISPLAY)
            check(EGL14.eglInitialize(eglDisplay, IntArray(1), 0, IntArray(1), 0))
            val config = arrayOfNulls<android.opengl.EGLConfig>(1)
            val count = IntArray(1)
            val attributes = intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, 0x3142, 1, EGL14.EGL_NONE)
            check(EGL14.eglChooseConfig(eglDisplay, attributes, 0, config, 0, 1, count, 0) && count[0] == 1)
            eglContext = EGL14.eglCreateContext(eglDisplay, config[0], EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            check(eglContext != EGL14.EGL_NO_CONTEXT)
            encoderWindow = EGL14.eglCreateWindowSurface(eglDisplay, config[0], encoderInput,
                intArrayOf(EGL14.EGL_NONE), 0)
            analysisWindow = EGL14.eglCreatePbufferSurface(eglDisplay, config[0],
                intArrayOf(EGL14.EGL_WIDTH, analysisWidth, EGL14.EGL_HEIGHT, analysisHeight, EGL14.EGL_NONE), 0)
            check(encoderWindow != EGL14.EGL_NO_SURFACE && analysisWindow != EGL14.EGL_NO_SURFACE)
            current(encoderWindow)
            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            texture = id[0]
            check(texture != 0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            for (p in listOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER))
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, p, GLES20.GL_LINEAR)
            for (p in listOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T))
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, p, GLES20.GL_CLAMP_TO_EDGE)
            program = makeProgram()
            source = SurfaceTexture(texture).also {
                it.setDefaultBufferSize(width, height)
                it.setOnFrameAvailableListener({ consume() }, handler)
            }
            captureSurface = Surface(source)
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    fun attach(consentedProjection: MediaProjection, densityDpi: Int) {
        requireOwner()
        check(!ended && !attemptedAttach)
        require(densityDpi > 0)
        // Android 14+ consent is single-use. A failed attach is not retried.
        attemptedAttach = true
        inputDisplay = checkNotNull(consentedProjection.createVirtualDisplay(
            "BattleCapturePrivate", width, height, densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, checkNotNull(captureSurface), null, handler))
    }

    private fun consume() {
        requireOwner()
        if (ended) return
        try {
            val frame = checkNotNull(source)
            current(encoderWindow)
            frame.updateTexImage()
            val time = frame.timestamp
            if (time <= lastPtsNs || time <= 0L) return
            frame.getTransformMatrix(matrix)
            commit(encoderWindow, width, height)
            check(EGLExt.eglPresentationTimeANDROID(eglDisplay, encoderWindow, time))
            check(EGL14.eglSwapBuffers(eglDisplay, encoderWindow))
            lastPtsNs = time
            onPresented(time)
            if (lastAnalysisNs < 0L || time - lastAnalysisNs >= 500_000_000L) {
                lastAnalysisNs = time
                commit(analysisWindow, analysisWidth, analysisHeight)
                rgba.clear()
                GLES20.glReadPixels(0, 0, analysisWidth, analysisHeight, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, rgba)
                check(GLES20.glGetError() == GLES20.GL_NO_ERROR)
                // Borrowed until callback returns. RGBA rows are GL bottom-first.
                // The OCR caller may copy one work item only; never queue frames.
                rgba.rewind()
                analysis(time, rgba.asReadOnlyBuffer())
            }
        } catch (error: Exception) {
            close()
            onFailure(error)
        }
    }

    private fun current(window: android.opengl.EGLSurface) {
        check(EGL14.eglMakeCurrent(eglDisplay, window, window, eglContext))
    }

    private fun commit(window: android.opengl.EGLSurface, w: Int, h: Int) {
        current(window)
        GLES20.glViewport(0, 0, w, h)
        GLES20.glUseProgram(program)
        val pos = GLES20.glGetAttribLocation(program, "pos")
        val uv = GLES20.glGetAttribLocation(program, "uv")
        GLES20.glEnableVertexAttribArray(pos)
        GLES20.glEnableVertexAttribArray(uv)
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, vertices.position(0))
        GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 16, vertices.position(2))
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "texMatrix"), 1, false, matrix, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "tex"), 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        check(GLES20.glGetError() == GLES20.GL_NO_ERROR)
    }

    private fun makeProgram(): Int {
        fun shader(type: Int, code: String): Int {
            val handle = GLES20.glCreateShader(type)
            check(handle != 0)
            GLES20.glShaderSource(handle, code)
            GLES20.glCompileShader(handle)
            val status = IntArray(1)
            GLES20.glGetShaderiv(handle, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                GLES20.glDeleteShader(handle)
                error("Battle capture shader failed")
            }
            return handle
        }
        val vertex = shader(GLES20.GL_VERTEX_SHADER,
            "attribute vec2 pos; attribute vec2 uv; uniform mat4 texMatrix; varying vec2 xy;" +
                "void main(){gl_Position=vec4(pos,0.,1.);xy=(texMatrix*vec4(uv,0.,1.)).xy;}")
        val fragment = shader(GLES20.GL_FRAGMENT_SHADER,
            "#extension GL_OES_EGL_image_external : require\nprecision mediump float;" +
                "uniform samplerExternalOES tex;varying vec2 xy;void main(){gl_FragColor=texture2D(tex,xy);}")
        val linked = GLES20.glCreateProgram()
        GLES20.glAttachShader(linked, vertex)
        GLES20.glAttachShader(linked, fragment)
        GLES20.glLinkProgram(linked)
        GLES20.glDeleteShader(vertex)
        GLES20.glDeleteShader(fragment)
        val status = IntArray(1)
        GLES20.glGetProgramiv(linked, GLES20.GL_LINK_STATUS, status, 0)
        check(status[0] != 0)
        return linked
    }

    private fun requireOwner() = check(Looper.myLooper() == handler.looper)

    override fun close() {
        requireOwner()
        if (ended) return
        ended = true
        inputDisplay?.release()
        captureSurface?.release()
        source?.setOnFrameAvailableListener(null)
        source?.release()
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            if (encoderWindow != EGL14.EGL_NO_SURFACE && eglContext != EGL14.EGL_NO_CONTEXT &&
                EGL14.eglMakeCurrent(eglDisplay, encoderWindow, encoderWindow, eglContext)) {
                if (texture != 0) GLES20.glDeleteTextures(1, intArrayOf(texture), 0)
                if (program != 0) GLES20.glDeleteProgram(program)
            }
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (analysisWindow != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, analysisWindow)
            if (encoderWindow != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, encoderWindow)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(eglDisplay)
        }
    }
}
