package com.karthik.nexframe.engine

import android.graphics.Bitmap
import com.karthik.nexframe.nativebridge.NativeBridge
import com.karthik.nexframe.state.NexframeUiState
import java.nio.ByteBuffer

object RadixEngine {

    /**
     * Applies the live Radix C++ NDK pipeline directly to a Bitmap for instant preview
     * in the Radix tab without needing MediaProjection active.
     */
    fun processPreviewBitmap(src: Bitmap, state: NexframeUiState): Bitmap {
        val w = src.width
        val h = src.height
        val rgbaBitmap = if (src.config == Bitmap.Config.ARGB_8888) {
            src.copy(Bitmap.Config.ARGB_8888, true)
        } else {
            src.copy(Bitmap.Config.ARGB_8888, true)
        }

        val stride = w * 4
        val buf = ByteBuffer.allocateDirect(h * stride)
        rgbaBitmap.copyPixelsToBuffer(buf)
        buf.rewind()

        NativeBridge.nativeApplyRadixOnly(
            frameDirectBuffer = buf,
            width = w,
            height = h,
            strideBytes = stride,
            aiUpscale = state.radixAiUpscale,
            antiAliasing = state.radixAntiAliasing,
            textureBoost = state.radixTextureBoost,
            colorMode = state.radixColorMode.id,
            motionBlur = state.radixMotionBlur,
            sharpness = state.radixSharpness,
            saturation = state.radixSaturation,
            contrast = state.radixContrast,
            gamma = state.radixGamma,
            eyeProtection = state.eyeProtectionLevel,
            nightMode = state.nightModeEnabled
        )

        buf.rewind()
        rgbaBitmap.copyPixelsFromBuffer(buf)
        return rgbaBitmap
    }
}
