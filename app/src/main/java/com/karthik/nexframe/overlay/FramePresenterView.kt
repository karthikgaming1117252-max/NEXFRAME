package com.karthik.nexframe.overlay

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES20
import android.os.Build
import android.os.SystemClock
import android.view.Choreographer
import android.view.Surface
import android.view.TextureView
import com.karthik.nexframe.engine.FramePresentationBus
import com.karthik.nexframe.state.NexframeRepository
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLContext
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.egl.EGLSurface
import kotlin.math.max

/**
 * Translucent TextureView backed by EGL10 OpenGL ES 2.0 thread locked to Choreographer VSYNC.
 * Enforces strict frame staleness guard so outdated frames are never presented over newer real frames.
 */
class FramePresenterView(context: Context) : TextureView(context),
    TextureView.SurfaceTextureListener,
    Choreographer.FrameCallback {

    private var renderThread: GLRenderThread? = null
    private var targetSurfaceFps = 120f
    private var attached = false

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun updateTargetFps(fps: Float) {
        if (targetSurfaceFps != fps) {
            targetSurfaceFps = fps
            renderThread?.updateSurfaceFrameRate(fps)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onDetachedFromWindow() {
        attached = false
        Choreographer.getInstance().removeFrameCallback(this)
        stopRenderThread()
        super.onDetachedFromWindow()
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!attached) return
        val st = NexframeRepository.state.value
        val active = st.telemetry.isRunning && !st.beforeAfterBypass && !FramePresentationBus.skipCurrentFrame
        if (active || FramePresentationBus.isCurrentlyShowingInterpolated) {
            renderThread?.requestRender()
        }
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        stopRenderThread()
        renderThread = GLRenderThread(surface, width, height, targetSurfaceFps).apply { start() }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        renderThread?.updateViewport(width, height)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        stopRenderThread()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    private fun stopRenderThread() {
        renderThread?.shutdown()
        renderThread = null
    }

    private class GLRenderThread(
        private val surfaceTexture: SurfaceTexture,
        initialW: Int,
        initialH: Int,
        initialFps: Float
    ) : Thread("NexframeGLPresenter") {

        private val renderLock = Object()
        @Volatile private var running = true
        @Volatile private var renderPending = true
        @Volatile private var viewW = initialW.coerceAtLeast(1)
        @Volatile private var viewH = initialH.coerceAtLeast(1)
        @Volatile private var pendingFps = initialFps

        private var egl: EGL10? = null
        private var eglDisplay: EGLDisplay = EGL10.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL10.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL10.EGL_NO_SURFACE
        private var windowSurface: Surface? = null

        private var programId = 0
        private var texId = 0
        private var texW = 0
        private var texH = 0
        private var uploadBuf: ByteBuffer? = null
        private var aPosLoc = 0
        private var aTexLoc = 0
        private var uTexLoc = 0

        private var lastRenderedSeq = 0L
        private var subSlotIndex = 0
        private var phaseShowInterpolated = false
        private var wasCleared = true

        private val quadBuffer: FloatBuffer = ByteBuffer.allocateDirect(16 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(
                    floatArrayOf(
                        -1f, -1f, 0f, 1f,
                         1f, -1f, 1f, 1f,
                        -1f,  1f, 0f, 0f,
                         1f,  1f, 1f, 0f
                    )
                )
                position(0)
            }

        fun requestRender() {
            synchronized(renderLock) {
                renderPending = true
                renderLock.notifyAll()
            }
        }

        fun updateViewport(w: Int, h: Int) {
            viewW = w.coerceAtLeast(1)
            viewH = h.coerceAtLeast(1)
            requestRender()
        }

        fun updateSurfaceFrameRate(fps: Float) {
            pendingFps = fps
            applyFrameRateToSurface(windowSurface, fps)
        }

        fun shutdown() {
            running = false
            synchronized(renderLock) { renderLock.notifyAll() }
            try { join(400) } catch (_: InterruptedException) {}
        }

        override fun run() {
            if (!initEgl()) {
                releaseEgl()
                return
            }
            initGl()

            while (running) {
                synchronized(renderLock) {
                    while (!renderPending && running) {
                        try { renderLock.wait(80L) } catch (_: InterruptedException) {}
                    }
                    renderPending = false
                }
                if (!running) break
                val swapped = drawFrame()
                if (swapped) {
                    egl?.eglSwapBuffers(eglDisplay, eglSurface)
                }
            }

            releaseGl()
            releaseEgl()
        }

        private fun initEgl(): Boolean {
            val e = 0x3098 // EGL_CONTEXT_CLIENT_VERSION
            val instance = EGL10::class.java.cast(javax.microedition.khronos.egl.EGLContext.getEGL()) ?: return false
            egl = instance
            eglDisplay = instance.eglGetDisplay(EGL10.EGL_DEFAULT_DISPLAY)
            if (eglDisplay === EGL10.EGL_NO_DISPLAY) return false

            val version = IntArray(2)
            if (!instance.eglInitialize(eglDisplay, version)) return false

            val attribList = intArrayOf(
                EGL10.EGL_RED_SIZE, 8,
                EGL10.EGL_GREEN_SIZE, 8,
                EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_ALPHA_SIZE, 8,
                EGL10.EGL_RENDERABLE_TYPE, 4,
                EGL10.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!instance.eglChooseConfig(eglDisplay, attribList, configs, 1, numConfigs) || numConfigs[0] <= 0) {
                return false
            }
            val cfg = configs[0] ?: return false

            val ctxAttribs = intArrayOf(e, 2, EGL10.EGL_NONE)
            eglContext = instance.eglCreateContext(eglDisplay, cfg, EGL10.EGL_NO_CONTEXT, ctxAttribs)
            if (eglContext === EGL10.EGL_NO_CONTEXT) return false

            val surf = Surface(surfaceTexture)
            windowSurface = surf
            applyFrameRateToSurface(surf, pendingFps)

            eglSurface = instance.eglCreateWindowSurface(eglDisplay, cfg, surf, null)
            if (eglSurface === EGL10.EGL_NO_SURFACE) return false

            return instance.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        }

        private fun applyFrameRateToSurface(surf: Surface?, fps: Float) {
            if (surf == null || !surf.isValid) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    val compat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
                    } else {
                        Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
                    }
                    surf.setFrameRate(fps, compat)
                }
            }
        }

        private fun initGl() {
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERT_SRC)
            val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAG_SRC)
            programId = GLES20.glCreateProgram()
            GLES20.glAttachShader(programId, vs)
            GLES20.glAttachShader(programId, fs)
            GLES20.glLinkProgram(programId)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)

            aPosLoc = GLES20.glGetAttribLocation(programId, "aPos")
            aTexLoc = GLES20.glGetAttribLocation(programId, "aTex")
            uTexLoc = GLES20.glGetUniformLocation(programId, "uTex")

            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            texId = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }

        private fun drawFrame(): Boolean {
            GLES20.glViewport(0, 0, viewW, viewH)
            val st = NexframeRepository.state.value
            val nowNs = SystemClock.elapsedRealtimeNanos()
            val maxStaleNs = max(12_000_000L, (FramePresentationBus.expectedFrameIntervalNs * 0.90f).toLong())
            val frameFresh = (nowNs - FramePresentationBus.lastFrameCapturedNs) <= maxStaleNs

            if (!st.telemetry.isRunning || st.beforeAfterBypass || FramePresentationBus.skipCurrentFrame || !frameFresh) {
                return clearIfNeeded()
            }

            val seq = FramePresentationBus.sequenceId.get()
            val slotCount = FramePresentationBus.lastSlotCount.coerceIn(1, 2)
            if (seq != lastRenderedSeq) {
                lastRenderedSeq = seq
                subSlotIndex = 0
                phaseShowInterpolated = true
            } else {
                if (phaseShowInterpolated) {
                    subSlotIndex++
                    if (subSlotIndex >= slotCount) {
                        phaseShowInterpolated = false
                    }
                } else {
                    return clearIfNeeded()
                }
            }

            if (!phaseShowInterpolated) {
                return clearIfNeeded()
            }

            val (w, h) = FramePresentationBus.getDimensions()
            if (w <= 0 || h <= 0) {
                return clearIfNeeded()
            }

            if (texW != w || texH != h || uploadBuf == null) {
                texW = w
                texH = h
                uploadBuf = ByteBuffer.allocateDirect(w * h * 4)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
                )
            }

            val buf = uploadBuf ?: return clearIfNeeded()
            if (!FramePresentationBus.copyLatestForRender(subSlotIndex, buf, w, h)) {
                return clearIfNeeded()
            }

            wasCleared = false
            FramePresentationBus.isCurrentlyShowingInterpolated = true
            FramePresentationBus.presentedInterpolatedCount.incrementAndGet()

            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            GLES20.glTexSubImage2D(
                GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf
            )

            GLES20.glUseProgram(programId)
            quadBuffer.position(0)
            GLES20.glEnableVertexAttribArray(aPosLoc)
            GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)

            quadBuffer.position(2)
            GLES20.glEnableVertexAttribArray(aTexLoc)
            GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            GLES20.glUniform1i(uTexLoc, 0)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            // Stamp invisible 4x4 self-tag at left-middle edge so entire-screen MediaProjection skips self-draw
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
            GLES20.glScissor(0, (viewH / 2) - 2, 4, 4)
            GLES20.glClearColor(18f / 255f, 165f / 255f, 201f / 255f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            return true
        }

        private fun clearIfNeeded(): Boolean {
            FramePresentationBus.isCurrentlyShowingInterpolated = false
            if (wasCleared) return false
            wasCleared = true
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            return true
        }

        private fun compileShader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            return s
        }

        private fun releaseGl() {
            if (texId != 0) GLES20.glDeleteTextures(1, intArrayOf(texId), 0)
            if (programId != 0) GLES20.glDeleteProgram(programId)
        }

        private fun releaseEgl() {
            val e = egl ?: return
            if (eglDisplay !== EGL10.EGL_NO_DISPLAY) {
                e.eglMakeCurrent(eglDisplay, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_CONTEXT)
                if (eglSurface !== EGL10.EGL_NO_SURFACE) e.eglDestroySurface(eglDisplay, eglSurface)
                if (eglContext !== EGL10.EGL_NO_CONTEXT) e.eglDestroyContext(eglDisplay, eglContext)
                e.eglTerminate(eglDisplay)
            }
            windowSurface?.release()
            windowSurface = null
        }
    }

    companion object {
        private const val VERT_SRC = """
            attribute vec2 aPos;
            attribute vec2 aTex;
            varying vec2 vTex;
            void main() {
                vTex = aTex;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """

        private const val FRAG_SRC = """
            precision mediump float;
            varying vec2 vTex;
            uniform sampler2D uTex;
            void main() {
                gl_FragColor = texture2D(uTex, vTex);
            }
        """
    }
}
