#pragma once

#include <cstdint>
#include <vector>
#include <algorithm>
#include <cmath>
#include <thread>
#include <functional>

#if defined(__ARM_NEON) || defined(__aarch64__)
#include <arm_neon.h>
#endif

namespace nexframe {

struct MotionVector {
    int16_t dx;
    int16_t dy;
    uint16_t sad;
    uint8_t confidence; // 0 = occluded/scene-cut, 1 = reliable, 2 = static
    uint8_t pad;
};

struct FlowAnalysis {
    int cols = 0;
    int rows = 0;
    int skipReason = 0; // 0=OK, 1=STATIC_MENU, 2=SCENE_CUT_OR_POPUP, 3=FAST_TURN_GUARD
    float meanFrameDiff = 0.0f;
    float avgMotionPx = 0.0f;
    float highSadRatio = 0.0f;
};

struct RadixConfig {
    bool aiUpscale = false;
    bool antiAliasing = false;
    bool textureBoost = false;
    int colorMode = 0;
    float motionBlur = 0.0f;
    float sharpness = 20.0f;
    float saturation = 50.0f;
    float contrast = 50.0f;
    float gamma = 50.0f;
    float eyeProtection = 0.0f;
    bool nightMode = false;
};

inline uint8_t clampU8(int v) {
    return static_cast<uint8_t>(v < 0 ? 0 : (v > 255 ? 255 : v));
}

inline float clampF(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

// Execute row ranges across up to 4 threads cleanly
inline void parallelForRows(int totalRows, const std::function<void(int, int)>& fn) {
    constexpr int kMaxThreads = 4;
    if (totalRows < 32) {
        fn(0, totalRows);
        return;
    }
    std::thread workers[kMaxThreads - 1];
    const int chunk = (totalRows + kMaxThreads - 1) / kMaxThreads;
    int launched = 0;
    for (int t = 0; t < kMaxThreads - 1; ++t) {
        int r0 = t * chunk;
        int r1 = std::min(totalRows, r0 + chunk);
        if (r0 < r1) {
            workers[launched++] = std::thread(fn, r0, r1);
        }
    }
    int mainR0 = (kMaxThreads - 1) * chunk;
    if (mainR0 < totalRows) {
        fn(mainR0, totalRows);
    }
    for (int t = 0; t < launched; ++t) {
        workers[t].join();
    }
}

struct PyramidBuffers {
    std::vector<uint8_t> l0Prev, l0Curr;
    std::vector<uint8_t> l1Prev, l1Curr;
    std::vector<uint8_t> l2Prev, l2Curr;
    std::vector<MotionVector> vectors;
    std::vector<MotionVector> prevVectors;
    std::vector<MotionVector> tempVectors;
    std::vector<uint8_t> hudMask;
    std::vector<uint8_t> warpScratch;
};

FlowAnalysis computeHierarchicalOpticalFlow(
    const uint8_t* prevRgba,
    const uint8_t* currRgba,
    int width,
    int height,
    int strideBytes,
    int ghostProtectionLevel, // 0=Low, 1=Medium, 2=Ultra
    bool lowLatencyMode,
    PyramidBuffers& buf
);

void warpAndInterpolateFrame(
    const uint8_t* prevRgba,
    const uint8_t* currRgba,
    uint8_t* outRgba,
    int width,
    int height,
    int strideBytes,
    float alpha,
    int ghostProtectionLevel,
    bool proofModeTint,
    int proofColorRgb,
    PyramidBuffers& buf
);

void applyRadixPipeline(
    uint8_t* rgba,
    uint8_t* scratchRgba,
    int width,
    int height,
    int strideBytes,
    const RadixConfig& cfg,
    const std::vector<MotionVector>* vectors,
    int blockSize
);

bool probeVulkanSupport();

} // namespace nexframe
