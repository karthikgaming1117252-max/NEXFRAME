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
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.karthik.nexframe.nativebridge.NativeBridge
import com.karthik.nexframe.state.NexframeRepository
import com.karthik.nexframe.state.PerformanceMode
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

    // Reusable direct buffers (zero per-frame allocation)
    private val bufferLock = Any()
    private var capWidth = 320
    private var capHeight = 568
    private var screenW = 1080
    private var screenH = 1920
    private var screenDpi = 420
    private var stagingBuffer: ByteBuffer? = null
    private var prevBuffer: ByteBuffer? = null
    private var currBuffer: ByteBuffer? = null
    private var outBufferA: ByteBuffer? = null
    private var outBufferB: ByteBuffer? = null
    private var hasPrevFrame = false

    // Real FPS & timing telemetry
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
            if (!running.get()) return
            checkAndResizeCaptureSurface()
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

        // Mandatory on Android 14+ (API 34+) BEFORE createVirtualDisplay
        try {
            projection.registerCallback(projectionCallback, captureHandler)
        } catch (_: Throwable) {}

        displayManager.registerDisplayListener(displayListener, captureHandler)

        updateCaptureDimensions()
        allocateBuffersAndSurface(projection)

        nativeWindowStartNs = SystemClock.elapsedRealtimeNanos()
        lastNativeFrameNs = nativeWindowStartNs
        nativeFrameCount = 0
        synthesizedFrameCount = 0
        smoothedNativeFps = 0f
        smoothedGenFps = 0f

        startWorkerThread()

        NexframeRepository.updateTelemetry {
            it.copy(isRunning = true)
        }
    }

    private fun updateCaptureDimensions() {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        screenW = max(1, dm.widthPixels)
        screenH = max(1, dm.heightPixels)
        screenDpi = dm.densityDpi

        // Keep short side = 320px so NEON optical flow finishes in ~1.2ms on any orientation
        val shortSide = 320
        if (screenW <= screenH) {
            capWidth = shortSide
            capHeight = (((shortSide.toFloat() * screenH / screenW).toInt()) / 8) * 8
        } else {
            capHeight = shortSide
            capWidth = (((shortSide.toFloat() * screenW / screenH).toInt()) / 8) * 8
        }
        capWidth = capWidth.coerceAtLeast(240)
        capHeight = capHeight.coerceAtLeast(240)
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
        synchronized(frameSignalLock) {
            frameSignalLock.notifyAll()
        }
        stopRecording()

        try { displayManager.unregisterDisplayListener(displayListener) } catch (_: Throwable) {}
        try { mediaProjection?.unregisterCallback(projectionCallback) } catch (_: Throwable) {}
        try { virtualDisplay?.release() } catch (_: Throwable) {}
        virtualDisplay = null

        try {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        } catch (_: Throwable) {}
        imageReader = null

        try { workerThread?.join(300) } catch (_: Throwable) {}
        workerThread = null

        try { captureThread?.quitSafely() } catch (_: Throwable) {}
        captureThread = null
        captureHandler = null

        try { mediaProjection?.stop() } catch (_: Throwable) {}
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
                if (hasMic) {
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                }
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(outFile.absolutePath)
                setVideoSize(clampedW, clampedH)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                if (hasMic) {
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                }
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
        try { rec.stop() } catch (_: Throwable) {}
        try { rec.release() } catch (_: Throwable) {}
        try { recordDisplay?.release() } catch (_: Throwable) {}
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

                // Reject frames captured while our own OpenGL overlay was presenting an interpolated frame
                if (isSelfRenderedTagPresent(staging, w, h)) {
                    return
                }

                if (screenshotRequested.getAndSet(false)) {
                    saveScreenshot(staging, w, h)
                    staging.rewind()
                }

                // Swap staging -> currBuffer, currBuffer -> prevBuffer
                val oldPrev = prevBuffer
                prevBuffer = currBuffer
                currBuffer = staging
                stagingBuffer = oldPrev
            }

            // Record real native game frame timestamp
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
            try { image?.close() } catch (_: Throwable) {}
        }
    }

    private fun isSelfRenderedTagPresent(buf: ByteBuffer, w: Int, h: Int): Boolean {
        // Magic color #12A5C9 stamped at left-middle border (x = 2, y = h/2) by FramePresenterView
        val sampleX = 2.coerceIn(0, w - 1)
        val sampleY = (h / 2).coerceIn(0, h - 1)
        val idx = (sampleY * w + sampleX) * 4
        if (idx + 3 >= buf.capacity()) return false
        val r = buf.get(idx).toInt() and 0xFF
        val g = buf.get(idx + 1).toInt() and 0xFF
        val b = buf.get(idx + 2).toInt() and 0xFF
        return abs(r - 18) <= 18 && abs(g - 165) <= 18 && abs(b - 201) <= 18
    }

    private fun startWorkerThread() {
        workerThread = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
            while (running.get()) {
                synchronized(frameSignalLock) {
                    while (!pendingWork && running.get()) {
                        try {
                            frameSignalLock.wait(100L)
                        } catch (_: InterruptedException) {}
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
        val tempC = st.deviceStats.deviceTempC
        val thermalHot = tempC >= 43.0f

        val qualityLevel = when {
            !st.adaptiveQualityEnabled -> 2
            thermalHot -> 0
            st.performanceMode == PerformanceMode.BATTERY_SAVER -> 0
            st.performanceMode == PerformanceMode.BALANCED -> 1
            else -> 2
        }
        val blockSize = if (qualityLevel == 2) 8 else 16
        val searchRadius = when {
            st.lowLatencyMode && qualityLevel == 0 -> 4
            st.lowLatencyMode -> 6
            qualityLevel == 2 -> 8
            else -> 6
        }

        var flowMs = 0f
        var interpMs = 0f
        val radixMs = 0f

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
                flowMs = NativeBridge.nativeComputeFlowOnly(
                    prevDirectBuffer = prev,
                    currDirectBuffer = curr,
                    width = w,
                    height = h,
                    strideBytes = stride,
                    blockSize = blockSize,
                    searchRadius = searchRadius
                )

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
            hasPrevFrame = true
        }

        // Update real FPS telemetry every 500ms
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

            val qualityLabel = when (qualityLevel) {
                0 -> if (thermalHot) "Low (Thermal Guard)" else "Low (Power Save)"
                1 -> "Medium (Balanced)"
                else -> "High (Precision)"
            }

            val totalPipelineMs = flowMs + interpMs + radixMs
            NexframeRepository.updateTelemetry {
                it.copy(
                    isRunning = true,
                    nativeFps = smoothedNativeFps,
                    generatedFps = smoothedGenFps,
                    inputLatencyMs = max(1.0f, totalPipelineMs),
                    opticalFlowMs = flowMs,
                    interpMs = interpMs,
                    radixMs = radixMs,
                    frameTimeHistoryMs = frameTimeRing.toList(),
                    adaptiveQualityLabel = qualityLabel,
                    thermalWarning = thermalHot
                )
            }

            nativeWindowStartNs = nowNs
            nativeFrameCount = 0
            synthesizedFrameCount = 0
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
