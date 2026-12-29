package com.karthik.nexframe.engine

import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Zero-queue double-buffer bus between FrameEngine (2-frame NDK worker) and
 * FramePresenterView (Choreographer VSYNC TextureView) + VectorOverlayView.
 */
object FramePresentationBus {
    private val lock = Any()
    private var frameA: ByteBuffer? = null
    private var frameB: ByteBuffer? = null
    private var width = 0
    private var height = 0

    val sequenceId = AtomicLong(0L)
    @Volatile var lastFrameCapturedNs: Long = 0L
    @Volatile var lastFrameGeneratedNs: Long = 0L
    @Volatile var expectedFrameIntervalNs: Long = 16_666_667L
    @Volatile var lastSlotCount: Int = 1
    @Volatile var skipCurrentFrame: Boolean = false
    @Volatile var isCurrentlyShowingInterpolated: Boolean = false

    // Real count of interpolated frames drawn on screen (read by telemetry)
    val presentedInterpolatedCount = AtomicInteger(0)

    // Motion vectors for Ghosting Test Mode arrows
    private val vecLock = Any()
    private var latestVectors: ShortArray = ShortArray(0)
    private var latestVecCount: Int = 0
    private var vecCols: Int = 0
    private var vecRows: Int = 0

    fun ensureSize(w: Int, h: Int) {
        synchronized(lock) {
            val needed = w * h * 4
            if (width != w || height != h || frameA == null || frameA!!.capacity() < needed) {
                width = w
                height = h
                frameA = ByteBuffer.allocateDirect(needed)
                frameB = ByteBuffer.allocateDirect(needed)
            }
        }
    }

    fun publishInterpolatedFrames(
        srcA: ByteBuffer,
        srcB: ByteBuffer?,
        w: Int,
        h: Int,
        capturedNs: Long,
        generatedNs: Long,
        nativeIntervalNs: Long
    ) {
        ensureSize(w, h)
        synchronized(lock) {
            frameA?.let { dst ->
                dst.clear()
                srcA.rewind()
                dst.put(srcA)
                dst.rewind()
            }
            if (srcB != null) {
                frameB?.let { dst ->
                    dst.clear()
                    srcB.rewind()
                    dst.put(srcB)
                    dst.rewind()
                }
                lastSlotCount = 2
            } else {
                lastSlotCount = 1
            }
            skipCurrentFrame = false
            lastFrameCapturedNs = capturedNs
            lastFrameGeneratedNs = generatedNs
            expectedFrameIntervalNs = nativeIntervalNs.coerceIn(6_000_000L, 66_000_000L)
            sequenceId.incrementAndGet()
        }
    }

    fun publishSkip() {
        skipCurrentFrame = true
        isCurrentlyShowingInterpolated = false
    }

    fun copyLatestForRender(slotIndex: Int, target: ByteBuffer, expectedW: Int, expectedH: Int): Boolean {
        synchronized(lock) {
            if (skipCurrentFrame || width != expectedW || height != expectedH) return false
            val src = (if (slotIndex == 1 && lastSlotCount == 2 && frameB != null) frameB else frameA) ?: return false
            if (target.capacity() < src.capacity()) return false
            src.rewind()
            target.clear()
            target.put(src)
            target.rewind()
            src.rewind()
            return true
        }
    }

    fun getDimensions(): Pair<Int, Int> = synchronized(lock) { width to height }

    fun publishVectors(arr: ShortArray, count: Int, cols: Int, rows: Int) {
        synchronized(vecLock) {
            if (latestVectors.size < count * 3) {
                latestVectors = ShortArray(count * 3)
            }
            System.arraycopy(arr, 0, latestVectors, 0, count * 3)
            latestVecCount = count
            vecCols = cols
            vecRows = rows
        }
    }

    fun readVectors(outCopy: ShortArray): Triple<Int, Int, Int> {
        synchronized(vecLock) {
            val n = minOf(latestVecCount, outCopy.size / 3)
            if (n > 0) System.arraycopy(latestVectors, 0, outCopy, 0, n * 3)
            return Triple(n, vecCols, vecRows)
        }
    }

    fun reset() {
        synchronized(lock) {
            sequenceId.set(0L)
            lastFrameCapturedNs = 0L
            lastFrameGeneratedNs = 0L
            skipCurrentFrame = true
            isCurrentlyShowingInterpolated = false
            presentedInterpolatedCount.set(0)
        }
        synchronized(vecLock) {
            latestVecCount = 0
        }
    }
}
