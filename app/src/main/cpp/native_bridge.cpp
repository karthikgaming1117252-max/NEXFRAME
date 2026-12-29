#include <jni.h>
#include <chrono>
#include <mutex>
#include <vector>
#include "nexframe_types.h"

namespace nexframe {
void setVoiceConfig(int preset, float pitch, float speed, float echo, float bass, int sampleRate);
void processVoicePcm16(int16_t* samples, int numSamples);
}

namespace {

struct EngineState {
    std::mutex mutex;
    nexframe::PyramidBuffers pyramid;
    std::vector<uint8_t> radixScratch;
    nexframe::FlowAnalysis lastAnalysis;
    bool vulkanSupported = false;
    bool neonSupported = false;
    int activeBackend = 0; // 0 = CPU_NEON, 1 = OPENGL_ES, 2 = VULKAN
};

EngineState gEngine;

inline float elapsedMs(
    std::chrono::steady_clock::time_point t0,
    std::chrono::steady_clock::time_point t1
) {
    return std::chrono::duration<float, std::milli>(t1 - t0).count();
}

} // namespace

extern "C" {

JNIEXPORT jintArray JNICALL
Java_com_karthik_nexframe_nativebridge_NativeBridge_nativeInit(JNIEnv* env, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(gEngine.mutex);
    gEngine.vulkanSupported = nexframe::probeVulkanSupport();
#if NEXFRAME_HAS_NEON
    gEngine.neonSupported = true;
#else
    gEngine.neonSupported = false;
#endif
    gEngine.activeBackend = gEngine.vulkanSupported ? 2 : (gEngine.neonSupported ? 0 : 1);

    jintArray result = env->NewIntArray(3);
    jint vals[3] = {
        gEngine.vulkanSupported ? 1 : 0,
        gEngine.neonSupported ? 1 : 0,
        gEngine.activeBackend
    };
    env->SetIntArrayRegion(result, 0, 3, vals);
    return result;
}

/**
 * Returns [flowMs, skipReason (0=OK,1=STATIC,2=SCENE_CUT,3=FAST_TURN), avgMotionPx, cols, rows]
 */
JNIEXPORT jfloatArray JNICALL
Java_com_karthik_nexframe_nativebridge_NativeBridge_nativeAnalyzeFlow(
    JNIEnv* env,
    jobject /* thiz */,
    jobject prevDirectBuffer,
    jobject currDirectBuffer,
    jint width,
    jint height,
    jint strideBytes,
    jint ghostProtectionLevel,
    jboolean lowLatencyMode
) {
    auto* prevPtr = static_cast<uint8_t*>(env->GetDirectBufferAddress(prevDirectBuffer));
    auto* currPtr = static_cast<uint8_t*>(env->GetDirectBufferAddress(currDirectBuffer));
    jfloatArray out = env->NewFloatArray(5);
    jfloat vals[5] = {0.0f, 1.0f, 0.0f, 0.0f, 0.0f};

    if (!prevPtr || !currPtr || width < 32 || height < 32) {
        env->SetFloatArrayRegion(out, 0, 5, vals);
        return out;
    }

    std::lock_guard<std::mutex> lock(gEngine.mutex);
    auto t0 = std::chrono::steady_clock::now();
    gEngine.lastAnalysis = nexframe::computeHierarchicalOpticalFlow(
        prevPtr, currPtr, width, height, strideBytes,
        ghostProtectionLevel, lowLatencyMode == JNI_TRUE,
        gEngine.pyramid
    );
    auto t1 = std::chrono::steady_clock::now();

    vals[0] = elapsedMs(t0, t1);
    vals[1] = static_cast<float>(gEngine.lastAnalysis.skipReason);
    vals[2] = gEngine.lastAnalysis.avgMotionPx;
    vals[3] = static_cast<float>(gEngine.lastAnalysis.cols);
    vals[4] = static_cast<float>(gEngine.lastAnalysis.rows);
    env->SetFloatArrayRegion(out, 0, 5, vals);
    return out;
}

/**
 * Copies subsampled motion vectors [dx, dy, confidence] into outShortArray for Ghosting Test Vector Arrows UI.
 * Returns number of vectors copied.
 */
JNIEXPORT jint JNICALL
Java_com_karthik_nexframe_nativebridge_NativeBridge_nativeGetMotionVectors(
    JNIEnv* env,
    jobject /* thiz */,
    jshortArray outArray,
    jint maxEntries
) {
    std::lock_guard<std::mutex> lock(gEngine.mutex);
    const auto& vecs = gEngine.pyramid.vectors;
    const int count = std::min<int>(static_cast<int>(vecs.size()), maxEntries / 3);
    if (count <= 0) return 0;

    std::vector<jshort> tmp(static_cast<size_t>(count) * 3);
    for (int i = 0; i < count; ++i) {
        tmp[i * 3 + 0] = vecs[i].dx;
        tmp[i * 3 + 1] = vecs[i].dy;
        tmp[i * 3 + 2] = static_cast<jshort>(vecs[i].confidence);
    }
    env->SetShortArrayRegion(outArray, 0, count * 3, tmp.data());
    return count;
}

JNIEXPORT jfloat JNICALL
Java_com_karthik_nexframe_nativebridge_NativeBridge_nativeWarpInterpolate(
    JNIEnv* env,
    jobject /* thiz */,
    jobject prevDirectBuffer,
    jobject currDirectBuffer,
    jobject outDirectBuffer,
    jint width,
    jint height,
    jint strideBytes,
    jfloat alpha,
    jint ghostProtectionLevel,
    jboolean proofModeTint,
    jint proofColorRgb,
    jboolean aiUpscale,
    jboolean antiAliasing,
    jboolean textureBoost,
    jint colorMode,
    jfloat motionBlur,
    jfloat sharpness,
    jfloat saturation,
    jfloat contrast,
    jfloat gamma,
    jfloat eyeProtection,
    jboolean nightMode
) {
    auto* prevPtr = static_cast<uint8_t*>(env->GetDirectBufferAddress(prevDirectBuffer));
    auto* currPtr = static_cast<uint8_t*>(env->GetDirectBufferAddress(currDirectBuffer));
    auto* outPtr = static_cast<uint8_t*>(env->GetDirectBufferAddress(outDirectBuffer));
    if (!prevPtr || !currPtr || !outPtr || width < 16 || height < 16) return 0.0f;

    std::lock_guard<std::mutex> lock(gEngine.mutex);
    auto t0 = std::chrono::steady_clock::now();

    nexframe::warpAndInterpolateFrame(
        prevPtr, currPtr, outPtr, width, height, strideBytes,
        alpha, ghostProtectionLevel,
        proofModeTint == JNI_TRUE, proofColorRgb,
        gEngine.pyramid
    );

    // Only run full CPU Radix pass if user enabled any Radix feature (otherwise zero overhead!)
    const bool radixEnabled = (aiUpscale == JNI_TRUE) || (antiAliasing == JNI_TRUE) ||
                              (textureBoost == JNI_TRUE) || (colorMode != 0) ||
                              (motionBlur > 1.0f) || (std::abs(saturation - 50.0f) > 1.5f) ||
                              (std::abs(contrast - 50.0f) > 1.5f) || (std::abs(gamma - 50.0f) > 1.5f) ||
                              (eyeProtection > 1.0f) || (nightMode == JNI_TRUE);
    if (radixEnabled) {
        nexframe::RadixConfig cfg;
        cfg.aiUpscale = (aiUpscale == JNI_TRUE);
        cfg.antiAliasing = (antiAliasing == JNI_TRUE);
        cfg.textureBoost = (textureBoost == JNI_TRUE);
        cfg.colorMode = colorMode;
        cfg.motionBlur = motionBlur;
        cfg.sharpness = sharpness;
        cfg.saturation = saturation;
        cfg.contrast = contrast;
        cfg.gamma = gamma;
        cfg.eyeProtection = eyeProtection;
        cfg.nightMode = (nightMode == JNI_TRUE);

        const size_t needed = static_cast<size_t>(height) * static_cast<size_t>(strideBytes);
        if (gEngine.radixScratch.size() < needed) {
            gEngine.radixScratch.resize(needed);
        }
        nexframe::applyRadixPipeline(
            outPtr, gEngine.radixScratch.data(), width, height, strideBytes,
            cfg, &gEngine.pyramid.vectors, 16
        );
    }

    auto t1 = std::chrono::steady_clock::now();
    return elapsedMs(t0, t1);
}

JNIEXPORT jfloat JNICALL
Java_com_karthik_nexframe_nativebridge_NativeBridge_nativeApplyRadixOnly(
    JNIEnv* env,
    jobject /* thiz */,
    jobject frameDirectBuffer,
    jint width,
    jint height,
    jint strideBytes,
    jboolean aiUpscale,
    jboolean antiAliasing,
    jboolean textureBoost,
    jint colorMode,
    jfloat motionBlur,
    jfloat sharpness,
    jfloat saturation,
    jfloat contrast,
    jfloat gamma,
    jfloat eyeProtection,
    jboolean nightMode
) {
    auto* ptr = static_cast<uint8_t*>(env->GetDirectBufferAddress(frameDirectBuffer));
    if (!ptr || width <= 0 || height <= 0) return 0.0f;

    std::lock_guard<std::mutex> lock(gEngine.mutex);
    const size_t needed = static_cast<size_t>(height) * static_cast<size_t>(strideBytes);
    if (gEngine.radixScratch.size() < needed) {
        gEngine.radixScratch.resize(needed);
    }

    nexframe::RadixConfig cfg;
    cfg.aiUpscale = (aiUpscale == JNI_TRUE);
    cfg.antiAliasing = (antiAliasing == JNI_TRUE);
    cfg.textureBoost = (textureBoost == JNI_TRUE);
    cfg.colorMode = colorMode;
    cfg.motionBlur = motionBlur;
    cfg.sharpness = sharpness;
    cfg.saturation = saturation;
    cfg.contrast = contrast;
    cfg.gamma = gamma;
    cfg.eyeProtection = eyeProtection;
    cfg.nightMode = (nightMode == JNI_TRUE);

    auto t0 = std::chrono::steady_clock::now();
    nexframe::applyRadixPipeline(
        ptr, gEngine.radixScratch.data(), width, height, strideBytes,
        cfg, nullptr, 16
    );
    auto t1 = std::chrono::steady_clock::now();
    return elapsedMs(t0, t1);
}

JNIEXPORT void JNICALL
Java_com_karthik_nexframe_nativebridge_NativeBridge_nativeSetVoiceConfig(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jint preset,
    jfloat pitch,
    jfloat speed,
    jfloat echo,
    jfloat bass,
    jint sampleRate
) {
    nexframe::setVoiceConfig(preset, pitch, speed, echo, bass, sampleRate);
}

JNIEXPORT void JNICALL
Java_com_karthik_nexframe_nativebridge_NativeBridge_nativeProcessVoicePcm16(
    JNIEnv* env,
    jobject /* thiz */,
    jshortArray pcmBuffer,
    jint length
) {
    if (!pcmBuffer || length <= 0) return;
    jshort* elements = env->GetShortArrayElements(pcmBuffer, nullptr);
    if (!elements) return;
    nexframe::processVoicePcm16(reinterpret_cast<int16_t*>(elements), length);
    env->ReleaseShortArrayElements(pcmBuffer, elements, 0);
}

} // extern "C"
