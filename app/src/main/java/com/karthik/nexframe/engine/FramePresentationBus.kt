package com.karthik.nexframe.engine

import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Lock-free double-buffered bridge between FrameEngine (NDK worker) and
 * FramePresenterView (OpenGL ES vsync presentation surface).
 */
object FramePresentationBus {
    private val lock = Any()
    private var frameA: ByteBuffer? = null
    private var frameB: ByteBuffer? = null
    private var width = 0
    private var height = 0

    // Sequence incremented whenever a new interpolated frame set is ready
    val sequenceId = AtomicLong(0L)
    @Volatile var lastFrameGeneratedNs: Long = 0L
    @Volatile var lastSelfPresentStartNs: Long = 0L
    @Volatile var isCurrentlyShowingInterpolated: Boolean = false

    // Count of real interpolated frames physically drawn to the OpenGL overlay
    val presentedInterpolatedCount = AtomicInteger(0)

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
        generatedNs: Long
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
            }
            lastFrameGeneratedNs = generatedNs
            sequenceId.incrementAndGet()
        }
    }

    fun copyLatestForRender(slotIndex: Int, target: ByteBuffer, expectedW: Int, expectedH: Int): Boolean {
        synchronized(lock) {
            if (width != expectedW || height != expectedH) return false
            val src = (if (slotIndex == 1 && frameB != null) frameB else frameA) ?: return false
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

    fun reset() {
        synchronized(lock) {
            sequenceId.set(0L)
            lastFrameGeneratedNs = 0L
            isCurrentlyShowingInterpolated = false
            presentedInterpolatedCount.set(0)
        }
    }
}
