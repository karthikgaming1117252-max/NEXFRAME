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

inline float clampF(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

// Optical Flow on 2x downsampled luma, outputting full-resolution vectors
int computeOpticalFlow(
    const uint8_t* prevRgba,
    const uint8_t* currRgba,
    int width,
    int height,
    int strideBytes,
    int fullBlockSize,
    int searchRadius,
    std::vector<uint8_t>& lumaPrev,
    std::vector<uint8_t>& lumaCurr,
    std::vector<MotionVector>& outVectors
);

// NEON-accelerated Frame Interpolation
void interpolateFrame(
    const uint8_t* prevRgba,
    const uint8_t* currRgba,
    uint8_t* outRgba,
    int width,
    int height,
    int strideBytes,
    float alpha,
    int fullBlockSize,
    const std::vector<MotionVector>& vectors,
    bool proofModeTint,
    int proofColorRgb
);

// Runtime Vulkan support probe
bool probeVulkanSupport();

} // namespace nexframe
