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

    external fun nativeComputeFlowOnly(
        prevDirectBuffer: ByteBuffer,
        currDirectBuffer: ByteBuffer,
        width: Int,
        height: Int,
        strideBytes: Int,
        blockSize: Int,
        searchRadius: Int
    ): Float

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

    external fun nativeProcessFramePair(
        prevDirectBuffer: ByteBuffer,
        currDirectBuffer: ByteBuffer,
        outDirectBuffer: ByteBuffer,
        width: Int,
        height: Int,
        strideBytes: Int,
        alpha: Float,
        blockSize: Int,
        searchRadius: Int,
        proofModeTint: Boolean,
        proofColorRgb: Int,
        aiUpscale: Boolean,
        antiAliasing: Boolean,
        textureBoost: Boolean,
        colorMode: Int,
        motionBlur: Float,
        sharpness: Float,
        saturation: Float,
        contrast: Float,
        gamma: Float,
        eyeProtection: Float,
        nightMode: Boolean
    ): FloatArray

    external fun nativeApplyRadixOnly(
        frameDirectBuffer: ByteBuffer,
        width: Int,
        height: Int,
        strideBytes: Int,
        aiUpscale: Boolean,
        antiAliasing: Boolean,
        textureBoost: Boolean,
        colorMode: Int,
        motionBlur: Float,
        sharpness: Float,
        saturation: Float,
        contrast: Float,
        gamma: Float,
        eyeProtection: Float,
        nightMode: Boolean
    ): Float

    external fun nativeSetVoiceConfig(
        preset: Int,
        pitch: Float,
        speed: Float,
        echo: Float,
        bass: Float,
        sampleRate: Int
    )

    external fun nativeProcessVoicePcm16(
        pcmBuffer: ShortArray,
        length: Int
    )
}
