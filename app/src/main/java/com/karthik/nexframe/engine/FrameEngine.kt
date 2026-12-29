package com.karthik.nexframe.engine

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import com.karthik.nexframe.nativebridge.NativeBridge
import com.karthik.nexframe.state.NexframeRepository
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max

class FrameEngine(private val context: Context) {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var workerThread: Thread? = null

    private val running = AtomicBoolean(false)
    private val frameSignalLock = Object()
    @Volatile private var pendingWork = false

    private val bufferLock = Any()
    private var capWidth = 480
    private var capHeight = 848
    private var screenW = 1080
    private var screenH = 1920
    private var screenDpi = 420
    private var stagingBuffer: ByteBuffer? = null
    private var prevBuffer: ByteBuffer? = null
    private var currBuffer: ByteBuffer? = null
    private var outBufferA: ByteBuffer? = null
    private var outBufferB: ByteBuffer? = null
    private var hasPrevFrame = false

    private var nativeWindowStartNs = 0L
    private var nativeFrameCount = 0
    private var synthesizedFrameCount = 0
    private var lastNativeFrameNs = 0L
    private var smoothedNativeFps = 0f
    private var smoothedGenFps = 0f
    private val frameTimeRing = ArrayDeque<Float>(48)

    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (running.get()) checkAndResizeCaptureSurface()
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stop()
        }
    }

    fun start(projection: MediaProjection) {
        if (running.getAndSet(true)) return
        mediaProjection = projection
        FramePresentationBus.reset()

        captureThread = HandlerThread("NexframeCaptureThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)

        // Mandatory on Android 14+ BEFORE createVirtualDisplay
        runCatching { projection.registerCallback(projectionCallback, captureHandler) }
        displayManager.registerDisplayListener(displayListener, captureHandler)

        updateCaptureDimensions()
        allocateBuffersAndSurface(projection)

        nativeWindowStartNs = SystemClock.elapsedRealtimeNanos()
        lastNativeFrameNs = nativeWindowStartNs
        nativeFrameCount = 0
        synthesizedFrameCount = 0
        smoothedNativeFps = 0f
        smoothedGenFps = 0f
        frameTimeRing.clear()

        startWorkerThread()
        NexframeRepository.updateTelemetry { it.copy(isRunning = true) }
    }

    private fun updateCaptureDimensions() {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        screenW = max(1, dm.widthPixels)
        screenH = max(1, dm.heightPixels)
        screenDpi = dm.densityDpi

        // Keep short side = 480 (multiple of 16) for crisp HD frames + <1ms 2x-downsampled NEON flow
        val shortSide = 480
        if (screenW <= screenH) {
            capWidth = shortSide
            capHeight = (((shortSide.toFloat() * screenH / screenW).toInt()) / 16) * 16
        } else {
            capHeight = shortSide
            capWidth = (((shortSide.toFloat() * screenW / screenH).toInt()) / 16) * 16
        }
        capWidth = capWidth.coerceAtLeast(256)
        capHeight = capHeight.coerceAtLeast(256)
    }

    private fun allocateBuffersAndSurface(projection: MediaProjection) {
        synchronized(bufferLock) {
            val byteSize = capWidth * capHeight * 4
            stagingBuffer = ByteBuffer.allocateDirect(byteSize)
            prevBuffer = ByteBuffer.allocateDirect(byteSize)
            currBuffer = ByteBuffer.allocateDirect(byteSize)
            outBufferA = ByteBuffer.allocateDirect(byteSize)
            outBufferB = ByteBuffer.allocateDirect(byteSize)
            hasPrevFrame = false
        }
        FramePresentationBus.ensureSize(capWidth, capHeight)

        imageReader?.setOnImageAvailableListener(null, null)
        imageReader?.close()
        imageReader = ImageReader.newInstance(capWidth, capHeight, PixelFormat.RGBA_8888, 3).apply {
            setOnImageAvailableListener({ reader ->
                onImageCaptured(reader)
            }, captureHandler)
        }

        if (virtualDisplay == null) {
            virtualDisplay = projection.createVirtualDisplay(
                "NEXFRAME_Engine",
                capWidth,
                capHeight,
                screenDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader!!.surface,
                null,
                captureHandler
            )
        } else {
            virtualDisplay?.surface = imageReader!!.surface
            virtualDisplay?.resize(capWidth, capHeight, screenDpi)
        }
    }

    private fun checkAndResizeCaptureSurface() {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        val newIsLandscape = dm.widthPixels > dm.heightPixels
        val curIsLandscape = capWidth > capHeight
        if (newIsLandscape != curIsLandscape || abs(dm.widthPixels - screenW) > 64) {
            val proj = mediaProjection ?: return
            updateCaptureDimensions()
            allocateBuffersAndSurface(proj)
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        synchronized(frameSignalLock) { frameSignalLock.notifyAll() }

        runCatching { displayManager.unregisterDisplayListener(displayListener) }
        runCatching { mediaProjection?.unregisterCallback(projectionCallback) }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        runCatching {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        }
        imageReader = null

        runCatching { workerThread?.join(300) }
        workerThread = null

        runCatching { captureThread?.quitSafely() }
        captureThread = null
        captureHandler = null

        runCatching { mediaProjection?.stop() }
        mediaProjection = null

        FramePresentationBus.reset()
        hasPrevFrame = false

        NexframeRepository.updateTelemetry {
            it.copy(
                isRunning = false,
                nativeFps = 0f,
                generatedFps = 0f,
                inputLatencyMs = 0f
            )
        }
    }

    private fun onImageCaptured(reader: ImageReader) {
        if (!running.get()) return
        var image: Image? = null
        try {
            image = reader.acquireLatestImage() ?: return
            val nowNs = SystemClock.elapsedRealtimeNanos()
            val plane = image.planes[0]
            val srcBuf = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride

            synchronized(bufferLock) {
                val staging = stagingBuffer ?: return
                val w = capWidth
                val h = capHeight
                val compactStride = w * 4
                if (staging.capacity() < h * compactStride) return

                staging.rewind()
                if (rowStride == compactStride && pixelStride == 4) {
                    staging.put(srcBuf)
                } else {
                    val rowBytes = ByteArray(compactStride)
                    for (y in 0 until h) {
                        srcBuf.position(y * rowStride)
                        srcBuf.get(rowBytes, 0, compactStride)
                        staging.put(rowBytes)
                    }
                }
                staging.rewind()

                // Reject self-rendered frames from our TextureView overlay
                if (isSelfRenderedTagPresent(staging, w, h)) {
                    return
                }

                val oldPrev = prevBuffer
                prevBuffer = currBuffer
                currBuffer = staging
                stagingBuffer = oldPrev
            }

            val deltaMs = (nowNs - lastNativeFrameNs) / 1_000_000f
            lastNativeFrameNs = nowNs
            if (deltaMs in 2.0f..250.0f) {
                if (frameTimeRing.size >= 48) frameTimeRing.removeFirst()
                frameTimeRing.addLast(deltaMs)
            }
            nativeFrameCount++

            synchronized(frameSignalLock) {
                pendingWork = true
                frameSignalLock.notifyAll()
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { image?.close() }
        }
    }

    private fun isSelfRenderedTagPresent(buf: ByteBuffer, w: Int, h: Int): Boolean {
        val sampleX = 2.coerceIn(0, w - 1)
        val sampleY = (h / 2).coerceIn(0, h - 1)
        val idx = (sampleY * w + sampleX) * 4
        if (idx + 3 >= buf.capacity()) return false
        val r = buf.get(idx).toInt() and 0xFF
        val g = buf.get(idx + 1).toInt() and 0xFF
        val b = buf.get(idx + 2).toInt() and 0xFF
        return abs(r - 18) <= 20 && abs(g - 165) <= 20 && abs(b - 201) <= 20
    }

    private fun startWorkerThread() {
        workerThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            while (running.get()) {
                synchronized(frameSignalLock) {
                    while (!pendingWork && running.get()) {
                        try { frameSignalLock.wait(100L) } catch (_: InterruptedException) {}
                    }
                    pendingWork = false
                }
                if (!running.get()) break
                runNdkInterpolationStep()
            }
        }, "NexframeNdkWorker").apply { start() }
    }

    private fun runNdkInterpolationStep() {
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val st = NexframeRepository.state.value
        val multiplier = st.fpsMultiplier.factor

        val blockSize = if (st.adaptiveQualityEnabled && !st.framePacingEnabled) 16 else 16
        val searchRadius = if (st.lowLatencyMode) 6 else 8

        var flowMs = 0f
        var interpMs = 0f

        synchronized(bufferLock) {
            val prev = prevBuffer
            val curr = currBuffer
            val outA = outBufferA
            val outB = outBufferB
            val w = capWidth
            val h = capHeight
            val stride = w * 4

            if (prev != null && curr != null && outA != null && outB != null && hasPrevFrame && multiplier > 1) {
                prev.rewind()
                curr.rewind()
                val flowStats = NativeBridge.nativeComputeFlowOnly(
                    prevDirectBuffer = prev,
                    currDirectBuffer = curr,
                    width = w,
                    height = h,
                    strideBytes = stride,
                    blockSize = blockSize,
                    searchRadius = searchRadius
                )
                flowMs = flowStats.getOrElse(0) { 0f }
                val activeBlocks = flowStats.getOrElse(1) { 0f }.toInt()

                // Only synthesize & overlay intermediate frames when motion is detected (or Proof Mode active)
                if (activeBlocks > 0 || st.proofModeEnabled) {
                    if (multiplier == 2) {
                        prev.rewind()
                        curr.rewind()
                        outA.rewind()
                        interpMs = NativeBridge.nativeInterpolateCached(
                            prevDirectBuffer = prev,
                            currDirectBuffer = curr,
                            outDirectBuffer = outA,
                            width = w,
                            height = h,
                            strideBytes = stride,
                            alpha = 0.5f,
                            proofModeTint = st.proofModeEnabled,
                            proofColorRgb = st.proofColorHex
                        )
                        synthesizedFrameCount++
                        FramePresentationBus.publishInterpolatedFrames(outA, null, w, h, nowNs)
                    } else {
                        prev.rewind()
                        curr.rewind()
                        outA.rewind()
                        interpMs += NativeBridge.nativeInterpolateCached(
                            prevDirectBuffer = prev,
                            currDirectBuffer = curr,
                            outDirectBuffer = outA,
                            width = w,
                            height = h,
                            strideBytes = stride,
                            alpha = 0.33f,
                            proofModeTint = st.proofModeEnabled,
                            proofColorRgb = st.proofColorHex
                        )
                        prev.rewind()
                        curr.rewind()
                        outB.rewind()
                        interpMs += NativeBridge.nativeInterpolateCached(
                            prevDirectBuffer = prev,
                            currDirectBuffer = curr,
                            outDirectBuffer = outB,
                            width = w,
                            height = h,
                            strideBytes = stride,
                            alpha = 0.67f,
                            proofModeTint = st.proofModeEnabled,
                            proofColorRgb = st.proofColorHex
                        )
                        synthesizedFrameCount += 2
                        FramePresentationBus.publishInterpolatedFrames(outA, outB, w, h, nowNs)
                    }
                }
            }
            hasPrevFrame = true
        }

        val windowElapsedNs = nowNs - nativeWindowStartNs
        if (windowElapsedNs >= 500_000_000L) {
            val sec = windowElapsedNs / 1_000_000_000f
            val instNative = nativeFrameCount / sec
            val presentedInterp = FramePresentationBus.presentedInterpolatedCount.getAndSet(0)
            val totalGenCount = if (st.overlayActive && multiplier > 1) {
                nativeFrameCount + presentedInterp
            } else {
                nativeFrameCount + synthesizedFrameCount
            }
            val instGen = totalGenCount / sec

            smoothedNativeFps = if (smoothedNativeFps == 0f) instNative else (smoothedNativeFps * 0.35f + instNative * 0.65f)
            smoothedGenFps = if (smoothedGenFps == 0f) instGen else (smoothedGenFps * 0.35f + instGen * 0.65f)

            val qualityLabel = when {
                st.lowLatencyMode -> "Low Latency"
                st.framePacingEnabled -> "Frame Paced"
                st.adaptiveQualityEnabled -> "Adaptive"
                else -> "Standard"
            }

            val totalPipelineMs = flowMs + interpMs
            NexframeRepository.updateTelemetry {
                it.copy(
                    isRunning = true,
                    nativeFps = smoothedNativeFps,
                    generatedFps = smoothedGenFps,
                    inputLatencyMs = max(0.8f, totalPipelineMs),
                    opticalFlowMs = flowMs,
                    interpMs = interpMs,
                    frameTimeHistoryMs = frameTimeRing.toList(),
                    adaptiveQualityLabel = qualityLabel
                )
            }

            nativeWindowStartNs = nowNs
            nativeFrameCount = 0
            synthesizedFrameCount = 0
        }
    }
}
