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
    std::vector<uint8_t> lumaPrev;
    std::vector<uint8_t> lumaCurr;
    std::vector<nexframe::MotionVector> vectors;
    std::vector<uint8_t> radixScratch;
    bool vulkanSupported = false;
    bool neonSupported = false;
    int activeBackend = 0; // 0 = CPU_NEON, 1 = OPENGL_ES, 2 = VULKAN
    int cachedBlockSize = 16;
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

JNIEXPORT jfloat JNICALL
Java_com_karthik_nexframe_nativebridge_NativeBridge_nativeComputeFlowOnly(
    JNIEnv* env,
    jobject /* thiz */,
    jobject prevDirectBuffer,
    jobject currDirectBuffer,
    jint width,
    jint height,
    jint strideBytes,
    jint blockSize,
    jint searchRadius
) {
    auto* prevPtr = static_cast<uint8_t*>(env->GetDirectBufferAddress(prevDirectBuffer));
    auto* currPtr = static_cast<uint8_t*>(env->GetDirectBufferAddress(currDirectBuffer));
    if (!prevPtr || !currPtr || width <= 0 || height <= 0) return 0.0f;

    std::lock_guard<std::mutex> lock(gEngine.mutex);
    gEngine.cachedBlockSize = blockSize;
    auto t0 = std::chrono::steady_clock::now();
    nexframe::computeOpticalFlow(
        prevPtr, currPtr, width, height, strideBytes,
        blockSize, searchRadius,
        gEngine.lumaPrev, gEngine.lumaCurr, gEngine.vectors
    );
    auto t1 = std::chrono::steady_clock::now();
    return elapsedMs(t0, t1);
}

JNIEXPORT jfloat JNICALL
Java_com_karthik_nexframe_nativebridge_NativeBridge_nativeInterpolateCached(
    JNIEnv* env,
    jobject /* thiz */,
    jobject prevDirectBuffer,
    jobject currDirectBuffer,
    jobject outDirectBuffer,
    jint width,
    jint height,
    jint strideBytes,
    jfloat alpha,
    jboolean proofModeTint,
    jint proofColorRgb
) {
    auto* prevPtr = static_cast<uint8_t*>(env->GetDirectBufferAddress(prevDirectBuffer));
    auto* currPtr = static_cast<uint8_t*>(env->GetDirectBufferAddress(currDirectBuffer));
    auto* outPtr = static_cast<uint8_t*>(env->GetDirectBufferAddress(outDirectBuffer));
    if (!prevPtr || !currPtr || !outPtr || width <= 0 || height <= 0) return 0.0f;

    std::lock_guard<std::mutex> lock(gEngine.mutex);
    auto t0 = std::chrono::steady_clock::now();
    nexframe::interpolateFrame(
        prevPtr, currPtr, outPtr, width, height, strideBytes,
        alpha, gEngine.cachedBlockSize, gEngine.vectors,
        proofModeTint == JNI_TRUE, proofColorRgb
    );
    auto t1 = std::chrono::steady_clock::now();
    return elapsedMs(t0, t1);
}

JNIEXPORT jfloatArray JNICALL
Java_com_karthik_nexframe_nativebridge_NativeBridge_nativeProcessFramePair(
    JNIEnv* env,
    jobject /* thiz */,
    jobject prevDirectBuffer,
    jobject currDirectBuffer,
    jobject outDirectBuffer,
    jint width,
    jint height,
    jint strideBytes,
    jfloat alpha,
    jint blockSize,
    jint searchRadius,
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

    jfloatArray timings = env->NewFloatArray(3);
    jfloat tVals[3] = {0.0f, 0.0f, 0.0f};

    if (!prevPtr || !currPtr || !outPtr || width <= 0 || height <= 0) {
        env->SetFloatArrayRegion(timings, 0, 3, tVals);
        return timings;
    }

    std::lock_guard<std::mutex> lock(gEngine.mutex);
    gEngine.cachedBlockSize = blockSize;

    auto t0 = std::chrono::steady_clock::now();
    nexframe::computeOpticalFlow(
        prevPtr, currPtr, width, height, strideBytes,
        blockSize, searchRadius,
        gEngine.lumaPrev, gEngine.lumaCurr, gEngine.vectors
    );
    auto t1 = std::chrono::steady_clock::now();

    nexframe::interpolateFrame(
        prevPtr, currPtr, outPtr, width, height, strideBytes,
        alpha, blockSize, gEngine.vectors,
        proofModeTint == JNI_TRUE, proofColorRgb
    );
    auto t2 = std::chrono::steady_clock::now();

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
        cfg, &gEngine.vectors, blockSize
    );
    auto t3 = std::chrono::steady_clock::now();

    tVals[0] = elapsedMs(t0, t1);
    tVals[1] = elapsedMs(t1, t2);
    tVals[2] = elapsedMs(t2, t3);
    env->SetFloatArrayRegion(timings, 0, 3, tVals);
    return timings;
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
