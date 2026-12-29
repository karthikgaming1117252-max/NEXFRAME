#pragma once

#include <cstdint>
#include <vector>
#include <algorithm>
#include <cmath>

#if defined(__ARM_NEON) || defined(__aarch64__)
#include <arm_neon.h>
#endif

namespace nexframe {

struct MotionVector {
    int16_t dx;
    int16_t dy;
    uint16_t sad;
};

struct RadixConfig {
    bool aiUpscale = true;
    bool antiAliasing = true;
    bool textureBoost = true;
    int colorMode = 0; // 0=Off, 1=Colorful, 2=Vivid, 3=AMOLED Black, 4=HDR Boost
    float motionBlur = 0.0f; // 0..100
    float sharpness = 25.0f; // 0..100
    float saturation = 50.0f; // 0..100 (50 = neutral)
    float contrast = 50.0f;   // 0..100 (50 = neutral)
    float gamma = 50.0f;      // 0..100 (50 = 1.0)
    float eyeProtection = 0.0f; // 0..100 blue light filter
    bool nightMode = false;
};

struct EngineMetrics {
    float lastFlowMs = 0.0f;
    float lastInterpMs = 0.0f;
    float lastRadixMs = 0.0f;
    bool vulkanAvailable = false;
    bool neonAvailable = false;
    int activeBackend = 0; // 0=CPU_NEON, 1=OPENGL_ES, 2=VULKAN
    int adaptiveQualityLevel = 2; // 0=Low, 1=Medium, 2=High
};

inline uint8_t clampU8(int v) {
    return static_cast<uint8_t>(v < 0 ? 0 : (v > 255 ? 255 : v));
}

inline float clampF(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

// Optical Flow declarations
void computeOpticalFlow(
    const uint8_t* prevRgba,
    const uint8_t* currRgba,
    int width,
    int height,
    int strideBytes,
    int blockSize,
    int searchRadius,
    std::vector<uint8_t>& lumaPrev,
    std::vector<uint8_t>& lumaCurr,
    std::vector<MotionVector>& outVectors
);

// Frame Interpolation declarations
void interpolateFrame(
    const uint8_t* prevRgba,
    const uint8_t* currRgba,
    uint8_t* outRgba,
    int width,
    int height,
    int strideBytes,
    float alpha, // 0.0..1.0
    int blockSize,
    const std::vector<MotionVector>& vectors,
    bool proofModeTint,
    int proofColorRgb
);

// Radix Post-Processing declarations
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

// Backend probe
bool probeVulkanSupport();

} // namespace nexframe
