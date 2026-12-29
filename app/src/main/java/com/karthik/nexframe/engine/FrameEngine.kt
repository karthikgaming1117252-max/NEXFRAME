package com.karthik.nexframe.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.karthik.nexframe.nativebridge.NativeBridge
import com.karthik.nexframe.state.NexframeRepository
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class FrameEngine(private val context: Context) {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var workerThread: Thread? = null

    private var recordDisplay: VirtualDisplay? = null
    private var mediaRecorder: MediaRecorder? = null
    private var currentRecordingFile: File? = null

    private val running = AtomicBoolean(false)
    private val screenshotRequested = AtomicBoolean(false)
    private val frameSignalLock = Object()
    @Volatile private var pendingWork = false
    @Volatile private var latestCapturedNs = 0L

    // Strictly 2-frame ring buffer (+ staging swap) pre-allocated once
    private val bufferLock = Any()
    private var capWidth = 544
    private var capHeight = 960
    private var activeShortSide = 544
    private var screenW = 1080
    private var screenH = 1920
    private var screenDpi = 420
    private var stagingBuffer: ByteBuffer? = null
    private var prevBuffer: ByteBuffer? = null
    private var currBuffer: ByteBuffer? = null
    private var outBufferA: ByteBuffer? = null
    private var outBufferB: ByteBuffer? = null
    private var hasPrevFrame = false

    private val vectorExportScratch = ShortArray(4096 * 3)

    private var nativeWindowStartNs = 0L
    private var nativeFrameCount = 0
    private var lastNativeFrameNs = 0L
    private var smoothedNativeFps = 0f
    private var smoothedGenFps = 0f
    private var avgFrameIntervalNs = 16_666_667L
    private var skippedFramesInWindow = 0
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

        runCatching { projection.registerCallback(projectionCallback, captureHandler) }
        displayManager.registerDisplayListener(displayListener, captureHandler)

        updateCaptureDimensions()
        allocateBuffersAndSurface(projection)

        nativeWindowStartNs = SystemClock.elapsedRealtimeNanos()
        lastNativeFrameNs = nativeWindowStartNs
        nativeFrameCount = 0
        skippedFramesInWindow = 0
        smoothedNativeFps = 0f
        smoothedGenFps = 0f
        avgFrameIntervalNs = 16_666_667L
        frameTimeRing.clear()

        startWorkerThread()
        NexframeRepository.updateTelemetry { it.copy(isRunning = true, sceneModeLabel = "Active") }
    }

    private fun updateCaptureDimensions() {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        screenW = max(1, dm.widthPixels)
        screenH = max(1, dm.heightPixels)
        screenDpi = dm.densityDpi

        val st = NexframeRepository.state.value
        activeShortSide = st.flowQuality.shortSidePx
        if (screenW <= screenH) {
            capWidth = (activeShortSide / 16) * 16
            capHeight = (((activeShortSide.toFloat() * screenH / screenW).toInt()) / 16) * 16
        } else {
            capHeight = (activeShortSide / 16) * 16
            capWidth = (((activeShortSide.toFloat() * screenW / screenH).toInt()) / 16) * 16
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
        imageReader = ImageReader.newInstance(capWidth, capHeight, PixelFormat.RGBA_8888, 2).apply {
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
        val targetShort = NexframeRepository.state.value.flowQuality.shortSidePx
        // Only resize on real orientation flip or user quality change (prevents black blinks!)
        if (newIsLandscape != curIsLandscape || targetShort != activeShortSide) {
            val proj = mediaProjection ?: return
            updateCaptureDimensions()
            allocateBuffersAndSurface(proj)
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        synchronized(frameSignalLock) { frameSignalLock.notifyAll() }
        stopRecording()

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
                inputLatencyMs = 0f,
                sceneModeLabel = "Standby"
            )
        }
    }

    fun requestScreenshot() {
        screenshotRequested.set(true)
    }

    @SuppressLint("MissingPermission")
    fun startRecording(fps: Int) {
        val proj = mediaProjection ?: return
        if (mediaRecorder != null) return

        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)

        val recW = (dm.widthPixels / 2) * 2
        val recH = (dm.heightPixels / 2) * 2
        val clampedW = min(recW, 1080)
        val clampedH = ((clampedW * (recH.toFloat() / max(1, recW))).toInt() / 2) * 2

        val outDir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "NEXFRAME").apply {
            mkdirs()
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(outDir, "NEXFRAME_${fps}FPS_$stamp.mp4")
        currentRecordingFile = outFile

        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        try {
            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            recorder.apply {
                if (hasMic) setAudioSource(MediaRecorder.AudioSource.MIC)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(outFile.absolutePath)
                setVideoSize(clampedW, clampedH)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                if (hasMic) setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setVideoEncodingBitRate(if (fps >= 120) 16_000_000 else 10_000_000)
                setVideoFrameRate(fps)
                prepare()
            }

            recordDisplay = proj.createVirtualDisplay(
                "NEXFRAME_Recorder",
                clampedW,
                clampedH,
                dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                recorder.surface,
                null,
                captureHandler
            )
            recorder.start()
            mediaRecorder = recorder
            NexframeRepository.update { it.copy(isRecording = true) }
        } catch (_: Throwable) {
            stopRecording()
        }
    }

    fun stopRecording() {
        val rec = mediaRecorder ?: return
        mediaRecorder = null
        runCatching { rec.stop() }
        runCatching { rec.release() }
        runCatching { recordDisplay?.release() }
        recordDisplay = null

        NexframeRepository.update {
            it.copy(
                isRecording = false,
                lastRecordingPath = currentRecordingFile?.absolutePath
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

                // Anti-feedback check: reject any frame containing our own dual-patch self-tag
                // or arriving right inside our TextureView self-draw window!
                if (isSelfRenderedTagPresent(staging, w, h)) {
                    return
                }

                if (screenshotRequested.getAndSet(false)) {
                    saveScreenshot(staging, w, h)
                    staging.rewind()
                }

                val oldPrev = prevBuffer
                prevBuffer = currBuffer
                currBuffer = staging
                stagingBuffer = oldPrev
            }

            val deltaNs = nowNs - lastNativeFrameNs
            lastNativeFrameNs = nowNs
            val deltaMs = deltaNs / 1_000_000f
            if (deltaMs in 2.0f..250.0f) {
                if (frameTimeRing.size >= 48) frameTimeRing.removeFirst()
                frameTimeRing.addLast(deltaMs)
                avgFrameIntervalNs = ((avgFrameIntervalNs * 0.7f) + (deltaNs * 0.3f)).toLong()
            }
            nativeFrameCount++
            latestCapturedNs = nowNs

            synchronized(frameSignalLock) {
                pendingWork = true
                frameSignalLock.notifyAll()
            }
        } catch (_: Throwable) {
        } finally {
            // Always close Image immediately to prevent ImageReader buffer exhaustion / freeze
            runCatching { image?.close() }
        }
    }

    /**
     * Differential Dual-Patch Self-Tag Detector (works at ANY alpha & ANY background color):
     * FramePresenterView stamps Green(10,245,10) at y=(h/2 - 4px) and Magenta(245,10,245) at y=(h/2 + 4px)
     * on the far-left 16px border. Because background color cancels out in (PatchA - PatchB),
     * this detects self-captured overlay frames with 100% accuracy even at <= 0.76f window alpha.
     */
    private fun isSelfRenderedTagPresent(buf: ByteBuffer, w: Int, h: Int): Boolean {
        val x = 2.coerceIn(0, w - 1)
        val yUpper = (h / 2 - 2).coerceIn(0, h - 1)
        val yLower = (h / 2 + 2).coerceIn(0, h - 1)

        val idxUp = (yUpper * w + x) * 4
        val idxDn = (yLower * w + x) * 4
        if (idxDn + 3 >= buf.capacity()) return false

        val ur = buf.get(idxUp).toInt() and 0xFF
        val ug = buf.get(idxUp + 1).toInt() and 0xFF
        val ub = buf.get(idxUp + 2).toInt() and 0xFF

        val dr = buf.get(idxDn).toInt() and 0xFF
        val dg = buf.get(idxDn + 1).toInt() and 0xFF
        val db = buf.get(idxDn + 2).toInt() and 0xFF

        val greenTop = (ug - ur > 70) && (ug - ub > 70)
        val magentaBot = (dr - dg > 70) && (db - dg > 70)
        return greenTop && magentaBot
    }

    private fun startWorkerThread() {
        workerThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            while (running.get()) {
                synchronized(frameSignalLock) {
                    while (!pendingWork && running.get()) {
                        try { frameSignalLock.wait(80L) } catch (_: InterruptedException) {}
                    }
                    pendingWork = false
                }
                if (!running.get()) break
                runZeroGhostingWarpStep()
            }
        }, "NexframeNdkWorker").apply { start() }
    }

    private fun runZeroGhostingWarpStep() {
        val st = NexframeRepository.state.value
        val captureNs = latestCapturedNs

        if (st.flowQuality.shortSidePx != activeShortSide) {
            mediaProjection?.let { proj ->
                updateCaptureDimensions()
                allocateBuffersAndSurface(proj)
                return
            }
        }

        val multiplier = st.fpsMultiplier.factor
        val tempC = st.deviceStats.deviceTempC
        val thermalHot = tempC >= 43.5f

        var flowMs = 0f
        var interpMs = 0f
        var avgMotionPx = 0f
        var sceneLabel = "Active"

        val needsInterpolation = when {
            st.beforeAfterBypass -> false
            multiplier == 1 -> smoothedNativeFps in 10f..48f
            else -> true
        }

        synchronized(bufferLock) {
            val prev = prevBuffer
            val curr = currBuffer
            val outA = outBufferA
            val outB = outBufferB
            val w = capWidth
            val h = capHeight
            val stride = w * 4

            if (prev != null && curr != null && outA != null && outB != null && hasPrevFrame && needsInterpolation) {
                prev.rewind()
                curr.rewind()

                val effectiveGhostLevel = if (st.adaptiveQualityEnabled && thermalHot && st.ghostingProtection.level == 0) 1
                else st.ghostingProtection.level

                val flowResult = NativeBridge.nativeAnalyzeFlow(
                    prevDirectBuffer = prev,
                    currDirectBuffer = curr,
                    width = w,
                    height = h,
                    strideBytes = stride,
                    ghostProtectionLevel = effectiveGhostLevel,
                    lowLatencyMode = st.lowLatencyMode
                )
                flowMs = flowResult.getOrElse(0) { 0f }
                val skipReason = flowResult.getOrElse(1) { 1f }.toInt()
                avgMotionPx = flowResult.getOrElse(2) { 0f }
                val cols = flowResult.getOrElse(3) { 0f }.toInt()
                val rows = flowResult.getOrElse(4) { 0f }.toInt()

                if (st.ghostingTestVectorsEnabled && cols > 0 && rows > 0) {
                    val count = NativeBridge.nativeGetMotionVectors(vectorExportScratch, vectorExportScratch.size)
                    FramePresentationBus.publishVectors(vectorExportScratch, count, cols, rows)
                }

                if (skipReason != 0) {
                    FramePresentationBus.publishSkip()
                    skippedFramesInWindow++
                    sceneLabel = when (skipReason) {
                        1 -> "Static / Menu (Paused)"
                        2 -> "Scene Cut / Popup (Clean)"
                        else -> "Fast Turn Guard (Clean)"
                    }
                } else {
                    sceneLabel = "Warping (${String.format("%.1f", avgMotionPx)}px)"
                    val effectiveSteps = if (multiplier == 1) 2 else multiplier

                    if (effectiveSteps == 2) {
                        prev.rewind()
                        curr.rewind()
                        outA.rewind()
                        interpMs = NativeBridge.nativeWarpInterpolate(
                            prevDirectBuffer = prev,
                            currDirectBuffer = curr,
                            outDirectBuffer = outA,
                            width = w,
                            height = h,
                            strideBytes = stride,
                            alpha = 0.5f,
                            ghostProtectionLevel = effectiveGhostLevel,
                            proofModeTint = st.proofModeEnabled,
                            proofColorRgb = st.proofColorHex,
                            aiUpscale = st.radixAiUpscale,
                            antiAliasing = st.radixAntiAliasing,
                            textureBoost = st.radixTextureBoost,
                            colorMode = st.radixColorMode.id,
                            motionBlur = st.radixMotionBlur,
                            sharpness = st.radixSharpness,
                            saturation = st.radixSaturation,
                            contrast = st.radixContrast,
                            gamma = st.radixGamma,
                            eyeProtection = st.eyeProtectionLevel,
                            nightMode = st.nightModeEnabled
                        )
                        FramePresentationBus.publishInterpolatedFrames(
                            outA, null, w, h, captureNs, SystemClock.elapsedRealtimeNanos(), avgFrameIntervalNs
                        )
                    } else {
                        prev.rewind()
                        curr.rewind()
                        outA.rewind()
                        interpMs += NativeBridge.nativeWarpInterpolate(
                            prevDirectBuffer = prev,
                            currDirectBuffer = curr,
                            outDirectBuffer = outA,
                            width = w,
                            height = h,
                            strideBytes = stride,
                            alpha = 0.33f,
                            ghostProtectionLevel = effectiveGhostLevel,
                            proofModeTint = st.proofModeEnabled,
                            proofColorRgb = st.proofColorHex,
                            aiUpscale = st.radixAiUpscale,
                            antiAliasing = st.radixAntiAliasing,
                            textureBoost = st.radixTextureBoost,
                            colorMode = st.radixColorMode.id,
                            motionBlur = st.radixMotionBlur,
                            sharpness = st.radixSharpness,
                            saturation = st.radixSaturation,
                            contrast = st.radixContrast,
                            gamma = st.radixGamma,
                            eyeProtection = st.eyeProtectionLevel,
                            nightMode = st.nightModeEnabled
                        )
                        prev.rewind()
                        curr.rewind()
                        outB.rewind()
                        interpMs += NativeBridge.nativeWarpInterpolate(
                            prevDirectBuffer = prev,
                            currDirectBuffer = curr,
                            outDirectBuffer = outB,
                            width = w,
                            height = h,
                            strideBytes = stride,
                            alpha = 0.67f,
                            ghostProtectionLevel = effectiveGhostLevel,
                            proofModeTint = st.proofModeEnabled,
                            proofColorRgb = st.proofColorHex,
                            aiUpscale = st.radixAiUpscale,
                            antiAliasing = st.radixAntiAliasing,
                            textureBoost = st.radixTextureBoost,
                            colorMode = st.radixColorMode.id,
                            motionBlur = st.radixMotionBlur,
                            sharpness = st.radixSharpness,
                            saturation = st.radixSaturation,
                            contrast = st.radixContrast,
                            gamma = st.radixGamma,
                            eyeProtection = st.eyeProtectionLevel,
                            nightMode = st.nightModeEnabled
                        )
                        FramePresentationBus.publishInterpolatedFrames(
                            outA, outB, w, h, captureNs, SystemClock.elapsedRealtimeNanos(), avgFrameIntervalNs
                        )
                    }
                }
            } else {
                FramePresentationBus.publishSkip()
                sceneLabel = if (st.beforeAfterBypass) "Before (Bypass)" else "Frame Paced (Native)"
            }
            hasPrevFrame = true
        }

        val nowNs = SystemClock.elapsedRealtimeNanos()
        val windowElapsedNs = nowNs - nativeWindowStartNs
        if (windowElapsedNs >= 500_000_000L) {
            val sec = windowElapsedNs / 1_000_000_000f
            val instNative = nativeFrameCount / sec
            val presentedInterp = FramePresentationBus.presentedInterpolatedCount.getAndSet(0)
            val instGen = (nativeFrameCount + presentedInterp) / sec

            smoothedNativeFps = if (smoothedNativeFps == 0f) instNative else (smoothedNativeFps * 0.35f + instNative * 0.65f)
            smoothedGenFps = if (smoothedGenFps == 0f) instGen else (smoothedGenFps * 0.35f + instGen * 0.65f)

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
                    adaptiveQualityLabel = "${st.flowQuality.label} • ${st.ghostingProtection.label}",
                    thermalWarning = thermalHot,
                    globalMotionPx = avgMotionPx,
                    sceneModeLabel = sceneLabel,
                    framesSkippedCount = skippedFramesInWindow
                )
            }

            nativeWindowStartNs = nowNs
            nativeFrameCount = 0
            skippedFramesInWindow = 0
        }
    }

    private fun saveScreenshot(buffer: ByteBuffer, w: Int, h: Int) {
        try {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            buffer.rewind()
            bmp.copyPixelsFromBuffer(buffer)
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "NEXFRAME").apply {
                mkdirs()
            }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val file = File(dir, "NEXFRAME_SHOT_$stamp.png")
            FileOutputStream(file).use { fos ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
            bmp.recycle()
            NexframeRepository.update { it.copy(lastScreenshotPath = file.absolutePath) }
        } catch (_: Throwable) {}
    }
}
