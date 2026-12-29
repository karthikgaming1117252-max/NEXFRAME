package com.karthik.nexframe.nativebridge

import java.nio.ByteBuffer

object NativeBridge {
    init {
        System.loadLibrary("nexframe_engine")
    }

    /**
     * Returns [vulkanSupported (0/1), neonSupported (0/1), activeBackend (0=CPU_NEON, 1=OPENGL_ES, 2=VULKAN)]
     */
    external fun nativeInit(): IntArray

    /**
     * Returns [flowElapsedMs, activeMotionBlocks]
     */
    external fun nativeComputeFlowOnly(
        prevDirectBuffer: ByteBuffer,
        currDirectBuffer: ByteBuffer,
        width: Int,
        height: Int,
        strideBytes: Int,
        blockSize: Int,
        searchRadius: Int
    ): FloatArray

    external fun nativeInterpolateCached(
        prevDirectBuffer: ByteBuffer,
        currDirectBuffer: ByteBuffer,
        outDirectBuffer: ByteBuffer,
        width: Int,
        height: Int,
        strideBytes: Int,
        alpha: Float,
        proofModeTint: Boolean,
        proofColorRgb: Int
    ): Float
}
