package com.karthik.nexframe.engine

import android.annotation.SuppressLint
import android.content.Context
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
import kotlin.math.max
import kotlin.math.min

class FrameEngine(private val context: Context) {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var recordDisplay: VirtualDisplay? = null
    private var mediaRecorder: MediaRecorder? = null
    private var currentRecordingFile: File? = null

    private val running = AtomicBoolean(false)
    private val screenshotRequested = AtomicBoolean(false)

    // Reusable direct buffers (zero per-frame allocation)
    private var capWidth = 540
    private var capHeight = 960
    private var prevBuffer: ByteBuffer? = null
    private var currBuffer: ByteBuffer? = null
    private var outBuffer: ByteBuffer? = null
    private var hasPrevFrame = false

    // Real FPS & timing telemetry
    private var nativeWindowStartNs = 0L
    private var nativeFrameCount = 0
    private var generatedFrameCount = 0
    private var lastNativeFrameNs = 0L
    private var smoothedNativeFps = 0f
    private var smoothedGenFps = 0f
    private val frameTimeRing = ArrayDeque<Float>(48)

    fun start(projection: MediaProjection) {
        if (running.getAndSet(true)) return
        mediaProjection = projection

        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)

        // Adaptive capture resolution: keeps optical flow + interpolation fast & memory-safe on 2GB RAM phones
        val aspect = dm.heightPixels.toFloat() / max(1, dm.widthPixels).toFloat()
        capWidth = 480
        capHeight = ((capWidth * aspect).toInt() / 8) * 8
        if (capHeight < 320) capHeight = 320

        val byteSize = capWidth * capHeight * 4
        prevBuffer = ByteBuffer.allocateDirect(byteSize)
        currBuffer = ByteBuffer.allocateDirect(byteSize)
        outBuffer = ByteBuffer.allocateDirect(byteSize)
        hasPrevFrame = false

        captureThread = HandlerThread("NexframeCaptureThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)

        imageReader = ImageReader.newInstance(capWidth, capHeight, PixelFormat.RGBA_8888, 3).apply {
            setOnImageAvailableListener({ reader ->
                processNextImage(reader)
            }, captureHandler)
        }

        virtualDisplay = projection.createVirtualDisplay(
            "NEXFRAME_Engine",
            capWidth,
            capHeight,
            dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null,
            captureHandler
        )

        nativeWindowStartNs = SystemClock.elapsedRealtimeNanos()
        lastNativeFrameNs = nativeWindowStartNs
        nativeFrameCount = 0
        generatedFrameCount = 0

        NexframeRepository.updateTelemetry {
            it.copy(isRunning = true)
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        stopRecording()

        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {}
        virtualDisplay = null

        try {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        } catch (_: Throwable) {}
        imageReader = null

        try {
            captureThread?.quitSafely()
        } catch (_: Throwable) {}
        captureThread = null
        captureHandler = null

        try {
            mediaProjection?.stop()
        } catch (_: Throwable) {}
        mediaProjection = null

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

        try {
            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(outFile.absolutePath)
                setVideoSize(clampedW, clampedH)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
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
        try {
            rec.stop()
        } catch (_: Throwable) {}
        try {
            rec.release()
        } catch (_: Throwable) {}
        try {
            recordDisplay?.release()
        } catch (_: Throwable) {}
        recordDisplay = null

        NexframeRepository.update {
            it.copy(
                isRecording = false,
                lastRecordingPath = currentRecordingFile?.absolutePath
            )
        }
    }

    private fun processNextImage(reader: ImageReader) {
        if (!running.get()) return
        var image: Image? = null
        try {
            image = reader.acquireLatestImage() ?: return
            val nowNs = SystemClock.elapsedRealtimeNanos()
            val plane = image.planes[0]
            val srcBuf = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride

            val curr = currBuffer ?: return
            val prev = prevBuffer ?: return
            val out = outBuffer ?: return

            // Copy ImageReader plane into compact RGBA direct buffer
            curr.rewind()
            val compactStride = capWidth * 4
            if (rowStride == compactStride && pixelStride == 4) {
                curr.put(srcBuf)
            } else {
                val rowBytes = ByteArray(compactStride)
                for (y in 0 until capHeight) {
                    srcBuf.position(y * rowStride)
                    srcBuf.get(rowBytes, 0, compactStride)
                    curr.put(rowBytes)
                }
            }
            curr.rewind()

            // Handle Screenshot request from overlay
            if (screenshotRequested.getAndSet(false)) {
                saveScreenshot(curr, capWidth, capHeight)
                curr.rewind()
            }

            // Real frame-to-frame timestamp delta (ms)
            val deltaMs = (nowNs - lastNativeFrameNs) / 1_000_000f
            lastNativeFrameNs = nowNs
            if (deltaMs in 1.0f..250.0f) {
                if (frameTimeRing.size >= 48) frameTimeRing.removeFirst()
                frameTimeRing.addLast(deltaMs)
            }

            val st = NexframeRepository.state.value
            val multiplier = st.fpsMultiplier.factor
            val tempC = st.deviceStats.deviceTempC
            val thermalHot = tempC >= 43.0f

            // Adaptive Quality: adjust optical flow blockSize & searchRadius dynamically
            val qualityLevel = when {
                !st.adaptiveQualityEnabled -> 2
                thermalHot -> 0
                st.performanceMode == PerformanceMode.BATTERY_SAVER -> 0
                st.performanceMode == PerformanceMode.BALANCED -> 1
                else -> 2
            }
            val blockSize = when (qualityLevel) {
                0 -> 16
                1 -> 16
                else -> 8
            }
            val searchRadius = when {
                st.lowLatencyMode && qualityLevel == 0 -> 4
                st.lowLatencyMode -> 6
                qualityLevel == 2 -> 10
                else -> 8
            }

            nativeFrameCount++
            generatedFrameCount++ // Native frame counted

            var flowMs = 0f
            var interpMs = 0f
            var radixMs = 0f

            if (hasPrevFrame && multiplier > 1) {
                val interpSteps = multiplier - 1
                for (stepIdx in 1..interpSteps) {
                    val alpha = stepIdx.toFloat() / multiplier.toFloat()
                    prev.rewind()
                    curr.rewind()
                    out.rewind()

                    val timings = NativeBridge.nativeProcessFramePair(
                        prevDirectBuffer = prev,
                        currDirectBuffer = curr,
                        outDirectBuffer = out,
                        width = capWidth,
                        height = capHeight,
                        strideBytes = compactStride,
                        alpha = alpha,
                        blockSize = blockSize,
                        searchRadius = searchRadius,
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
                    flowMs += timings.getOrElse(0) { 0f }
                    interpMs += timings.getOrElse(1) { 0f }
                    radixMs += timings.getOrElse(2) { 0f }
                    generatedFrameCount++
                }
            } else {
                // 1x mode or first frame: apply Radix enhancement directly
                curr.rewind()
                radixMs = NativeBridge.nativeApplyRadixOnly(
                    frameDirectBuffer = curr,
                    width = capWidth,
                    height = capHeight,
                    strideBytes = compactStride,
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
            }

            // Swap prev <-> curr without reallocating
            prevBuffer = curr
            currBuffer = prev
            hasPrevFrame = true

            // Compute real FPS every 500ms from real timestamps
            val windowElapsedNs = nowNs - nativeWindowStartNs
            if (windowElapsedNs >= 500_000_000L) {
                val sec = windowElapsedNs / 1_000_000_000f
                val instNative = nativeFrameCount / sec
                val instGen = generatedFrameCount / sec
                smoothedNativeFps = if (smoothedNativeFps == 0f) instNative else (smoothedNativeFps * 0.4f + instNative * 0.6f)
                smoothedGenFps = if (smoothedGenFps == 0f) instGen else (smoothedGenFps * 0.4f + instGen * 0.6f)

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
                        inputLatencyMs = max(1.2f, totalPipelineMs),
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
                generatedFrameCount = 0
            }
        } catch (_: Throwable) {
            // Never crash on transient surface resize or buffer contention
        } finally {
            try {
                image?.close()
            } catch (_: Throwable) {}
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
