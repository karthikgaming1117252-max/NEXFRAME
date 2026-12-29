#include <jni.h>
#include <chrono>
#include <mutex>
#include <vector>
#include "nexframe_types.h"

namespace {

struct EngineState {
    std::mutex mutex;
    std::vector<uint8_t> lumaPrev;
    std::vector<uint8_t> lumaCurr;
    std::vector<nexframe::MotionVector> vectors;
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

/**
 * Returns [flowElapsedMs, activeMotionBlocks]
 */
JNIEXPORT jfloatArray JNICALL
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
    jfloatArray out = env->NewFloatArray(2);
    jfloat vals[2] = {0.0f, 0.0f};

    if (!prevPtr || !currPtr || width <= 0 || height <= 0) {
        env->SetFloatArrayRegion(out, 0, 2, vals);
        return out;
    }

    std::lock_guard<std::mutex> lock(gEngine.mutex);
    gEngine.cachedBlockSize = blockSize;
    auto t0 = std::chrono::steady_clock::now();
    int activeBlocks = nexframe::computeOpticalFlow(
        prevPtr, currPtr, width, height, strideBytes,
        blockSize, searchRadius,
        gEngine.lumaPrev, gEngine.lumaCurr, gEngine.vectors
    );
    auto t1 = std::chrono::steady_clock::now();
    vals[0] = elapsedMs(t0, t1);
    vals[1] = static_cast<float>(activeBlocks);
    env->SetFloatArrayRegion(out, 0, 2, vals);
    return out;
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

} // extern "C"
