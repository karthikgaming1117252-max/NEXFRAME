#include "nexframe_types.h"
#include <dlfcn.h>
#include <cstring>

namespace nexframe {

bool probeVulkanSupport() {
#if NEXFRAME_HAS_VULKAN_LIB
    void* handle = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!handle) {
        return false;
    }
    typedef int (*PFN_vkEnumerateInstanceVersion)(uint32_t*);
    auto fnVersion = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(
        dlsym(handle, "vkEnumerateInstanceVersion")
    );
    uint32_t apiVersion = 0;
    bool supported = false;
    if (fnVersion && fnVersion(&apiVersion) == 0 && apiVersion >= ((1u << 22) | (0u << 12))) {
        supported = true;
    } else {
        void* fnCreate = dlsym(handle, "vkCreateInstance");
        supported = (fnCreate != nullptr);
    }
    dlclose(handle);
    return supported;
#else
    return false;
#endif
}

void interpolateFrame(
    const uint8_t* prevRgba,
    const uint8_t* currRgba,
    uint8_t* outRgba,
    int width,
    int height,
    int strideBytes,
    float alpha,
    int blockSize,
    const std::vector<MotionVector>& vectors,
    bool proofModeTint,
    int proofColorRgb
) {
    if (!prevRgba || !currRgba || !outRgba || width <= 0 || height <= 0) {
        return;
    }

    alpha = clampF(alpha, 0.0f, 1.0f);
    const int cols = width / blockSize;
    const int rows = height / blockSize;
    const bool hasVectors = (vectors.size() == static_cast<size_t>(cols) * static_cast<size_t>(rows));

    const int weightCurr = static_cast<int>(alpha * 256.0f + 0.5f);
    const int weightPrev = 256 - weightCurr;

    const int tintR = (proofColorRgb >> 16) & 0xFF;
    const int tintG = (proofColorRgb >> 8) & 0xFF;
    const int tintB = proofColorRgb & 0xFF;

    for (int y = 0; y < height; ++y) {
        uint8_t* dstRow = outRgba + y * strideBytes;
        const int by = std::min(y / blockSize, std::max(0, rows - 1));

        for (int x = 0; x < width; ++x) {
            int dx = 0;
            int dy = 0;
            bool highConfidence = true;

            if (hasVectors) {
                const int bx = std::min(x / blockSize, std::max(0, cols - 1));
                const MotionVector& mv = vectors[by * cols + bx];
                dx = mv.dx;
                dy = mv.dy;
                // Occlusion / scene-cut guard: if SAD is very high, fall back to clean temporal blend
                if (mv.sad > static_cast<uint16_t>(blockSize * blockSize * 28)) {
                    highConfidence = false;
                    dx = 0;
                    dy = 0;
                }
            }

            int prevX = x;
            int prevY = y;
            int currX = x;
            int currY = y;

            if (highConfidence && (dx != 0 || dy != 0)) {
                prevX = std::clamp(x - static_cast<int>(dx * alpha), 0, width - 1);
                prevY = std::clamp(y - static_cast<int>(dy * alpha), 0, height - 1);
                currX = std::clamp(x + static_cast<int>(dx * (1.0f - alpha)), 0, width - 1);
                currY = std::clamp(y + static_cast<int>(dy * (1.0f - alpha)), 0, height - 1);
            }

            const uint8_t* p0 = prevRgba + prevY * strideBytes + prevX * 4;
            const uint8_t* p1 = currRgba + currY * strideBytes + currX * 4;

            int r = (p0[0] * weightPrev + p1[0] * weightCurr) >> 8;
            int g = (p0[1] * weightPrev + p1[1] * weightCurr) >> 8;
            int b = (p0[2] * weightPrev + p1[2] * weightCurr) >> 8;

            if (proofModeTint) {
                // Proof Mode: Tint ONLY generated frames with 32% vivid color overlay
                r = (r * 174 + tintR * 82) >> 8;
                g = (g * 174 + tintG * 82) >> 8;
                b = (b * 174 + tintB * 82) >> 8;
            }

            dstRow[x * 4 + 0] = static_cast<uint8_t>(r);
            dstRow[x * 4 + 1] = static_cast<uint8_t>(g);
            dstRow[x * 4 + 2] = static_cast<uint8_t>(b);
            dstRow[x * 4 + 3] = 255;
        }
    }
}

} // namespace nexframe
