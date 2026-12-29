package com.karthik.nexframe.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.SystemClock
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import com.karthik.nexframe.engine.FramePresentationBus
import com.karthik.nexframe.state.NexframeRepository
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Hardware-accelerated OpenGL ES 2.0 overlay surface that presents real interpolated
 * frames from C++ NDK at the display's native 60/90/120/144Hz Choreographer vsync,
 * applying GPU Radix grading & Proof Mode tint with zero blocking of game touches.
 */
class FramePresenterView(context: Context) : GLSurfaceView(context), Choreographer.FrameCallback {

    private val renderer = FrameOverlayRenderer()
    private var attached = false
    private var targetSurfaceFps = 120f

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        setZOrderOnTop(true)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun updateTargetFps(fps: Float) {
        if (targetSurfaceFps != fps) {
            targetSurfaceFps = fps
            applySurfaceFrameRate(holder.surface, fps)
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        super.surfaceCreated(holder)
        applySurfaceFrameRate(holder.surface, targetSurfaceFps)
    }

    private fun applySurfaceFrameRate(surface: Surface?, fps: Float) {
        if (surface == null || !surface.isValid) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val compat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
                } else {
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
                }
                surface.setFrameRate(fps, compat)
            }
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
        super.onDetachedFromWindow()
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!attached) return
        val st = NexframeRepository.state.value
        if (st.telemetry.isRunning && st.fpsMultiplier.factor > 1) {
            requestRender()
        } else if (FramePresentationBus.isCurrentlyShowingInterpolated) {
            requestRender()
        }
        Choreographer.getInstance().postFrameCallback(this)
    }

    private class FrameOverlayRenderer : Renderer {
        private var programId = 0
        private var texId = 0
        private var texW = 0
        private var texH = 0
        private var uploadBuf: ByteBuffer? = null

        private var viewW = 1
        private var viewH = 1

        private var aPosLoc = 0
        private var aTexLoc = 0
        private var uTexLoc = 0
        private var uTexelSizeLoc = 0
        private var uSharpnessLoc = 0
        private var uSaturationLoc = 0
        private var uContrastLoc = 0
        private var uGammaLoc = 0
        private var uColorModeLoc = 0
        private var uEyeProtLoc = 0

        private var lastRenderedSeq = 0L
        private var subSlotIndex = 0
        private var phaseShowInterpolated = false

        private val quadBuffer: FloatBuffer = ByteBuffer.allocateDirect(16 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                // x, y, u, v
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

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            programId = createProgram(VERT_SRC, FRAG_SRC)
            aPosLoc = GLES20.glGetAttribLocation(programId, "aPos")
            aTexLoc = GLES20.glGetAttribLocation(programId, "aTex")
            uTexLoc = GLES20.glGetUniformLocation(programId, "uTex")
            uTexelSizeLoc = GLES20.glGetUniformLocation(programId, "uTexelSize")
            uSharpnessLoc = GLES20.glGetUniformLocation(programId, "uSharpness")
            uSaturationLoc = GLES20.glGetUniformLocation(programId, "uSaturation")
            uContrastLoc = GLES20.glGetUniformLocation(programId, "uContrast")
            uGammaLoc = GLES20.glGetUniformLocation(programId, "uGamma")
            uColorModeLoc = GLES20.glGetUniformLocation(programId, "uColorMode")
            uEyeProtLoc = GLES20.glGetUniformLocation(programId, "uEyeProt")

            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            texId = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            viewW = width.coerceAtLeast(1)
            viewH = height.coerceAtLeast(1)
            GLES20.glViewport(0, 0, viewW, viewH)
        }

        override fun onDrawFrame(gl: GL10?) {
            val st = NexframeRepository.state.value
            val nowNs = SystemClock.elapsedRealtimeNanos()
            val frameFresh = (nowNs - FramePresentationBus.lastFrameGeneratedNs) < 85_000_000L
            val multiplier = st.fpsMultiplier.factor

            if (!st.telemetry.isRunning || multiplier <= 1 || !frameFresh) {
                clearToTransparent()
                return
            }

            val seq = FramePresentationBus.sequenceId.get()
            if (seq != lastRenderedSeq) {
                lastRenderedSeq = seq
                subSlotIndex = 0
                phaseShowInterpolated = true
            } else {
                // Alternate between showing interpolated slot(s) and clearing to transparent
                // so the real game frame beneath is cleanly visible & captured.
                if (phaseShowInterpolated) {
                    subSlotIndex++
                    if (subSlotIndex >= (multiplier - 1)) {
                        phaseShowInterpolated = false
                    }
                } else {
                    clearToTransparent()
                    return
                }
            }

            if (!phaseShowInterpolated) {
                clearToTransparent()
                return
            }

            val (w, h) = FramePresentationBus.getDimensions()
            if (w <= 0 || h <= 0) {
                clearToTransparent()
                return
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

            val buf = uploadBuf ?: return
            if (!FramePresentationBus.copyLatestForRender(subSlotIndex, buf, w, h)) {
                clearToTransparent()
                return
            }

            FramePresentationBus.lastSelfPresentStartNs = nowNs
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
            GLES20.glUniform2f(uTexelSizeLoc, 1f / w.toFloat(), 1f / h.toFloat())

            var sharp = st.radixSharpness / 100f
            if (st.radixAiUpscale) sharp = maxOf(sharp, 0.35f)
            if (st.radixTextureBoost) sharp = minOf(1.0f, sharp + 0.2f)
            GLES20.glUniform1f(uSharpnessLoc, sharp)
            GLES20.glUniform1f(uSaturationLoc, st.radixSaturation / 50f)
            GLES20.glUniform1f(uContrastLoc, st.radixContrast / 50f)
            GLES20.glUniform1f(uGammaLoc, 0.5f + (st.radixGamma / 50f) * 0.5f)
            GLES20.glUniform1i(uColorModeLoc, st.radixColorMode.id)
            GLES20.glUniform1f(uEyeProtLoc, st.eyeProtectionLevel / 100f)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            // Stamp invisible 4x4 self-tag at left-middle border so entire-screen MediaProjection skips self-draw
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
            GLES20.glScissor(0, (viewH / 2) - 2, 6, 6)
            GLES20.glClearColor(18f / 255f, 165f / 255f, 201f / 255f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        }

        private fun clearToTransparent() {
            FramePresentationBus.isCurrentlyShowingInterpolated = false
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        }

        private fun createProgram(vs: String, fs: String): Int {
            val v = compileShader(GLES20.GL_VERTEX_SHADER, vs)
            val f = compileShader(GLES20.GL_FRAGMENT_SHADER, fs)
            val prog = GLES20.glCreateProgram()
            GLES20.glAttachShader(prog, v)
            GLES20.glAttachShader(prog, f)
            GLES20.glLinkProgram(prog)
            return prog
        }

        private fun compileShader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            return s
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
            uniform vec2 uTexelSize;
            uniform float uSharpness;
            uniform float uSaturation;
            uniform float uContrast;
            uniform float uGamma;
            uniform int uColorMode;
            uniform float uEyeProt;

            void main() {
                vec3 c = texture2D(uTex, vTex).rgb;
                if (uSharpness > 0.01) {
                    vec3 n = texture2D(uTex, vTex + vec2(0.0, uTexelSize.y)).rgb;
                    vec3 s = texture2D(uTex, vTex - vec2(0.0, uTexelSize.y)).rgb;
                    vec3 e = texture2D(uTex, vTex + vec2(uTexelSize.x, 0.0)).rgb;
                    vec3 w = texture2D(uTex, vTex - vec2(uTexelSize.x, 0.0)).rgb;
                    vec3 avg = (n + s + e + w) * 0.25;
                    c = clamp(c + (c - avg) * (uSharpness * 0.8), 0.0, 1.0);
                }

                float sat = uSaturation;
                float con = uContrast;
                if (uColorMode == 1) { sat *= 1.28; con *= 1.08; }
                else if (uColorMode == 2) { sat *= 1.45; con *= 1.18; }
                else if (uColorMode == 3) { c = max(c - vec3(0.05), 0.0); con *= 1.22; }
                else if (uColorMode == 4) { c = c * 1.08; con *= 1.14; sat *= 1.20; }

                c = pow(clamp(c, 0.0001, 1.0), vec3(1.0 / max(uGamma, 0.4)));
                c = clamp((c - 0.5) * con + 0.5, 0.0, 1.0);
                float lum = dot(c, vec3(0.299, 0.587, 0.114));
                c = clamp(mix(vec3(lum), c, sat), 0.0, 1.0);

                if (uEyeProt > 0.01) {
                    c.b *= (1.0 - uEyeProt * 0.42);
                    c.g *= (1.0 - uEyeProt * 0.12);
                }
                gl_FragColor = vec4(c, 1.0);
            }
        """
    }
}
