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

static inline void blendBlockRowZeroMotion(
    const uint8_t* p0,
    const uint8_t* p1,
    uint8_t* dst,
    int countPixels,
    int weightPrev,
    int weightCurr,
    bool proofModeTint,
    int tintR,
    int tintG,
    int tintB
) {
    int x = 0;
#if defined(__ARM_NEON) || defined(__aarch64__)
    if (!proofModeTint) {
        const uint8x8_t w0 = vdup_n_u8(static_cast<uint8_t>(std::min(255, weightPrev)));
        const uint8x8_t w1 = vdup_n_u8(static_cast<uint8_t>(std::min(255, weightCurr)));
        for (; x + 8 <= countPixels; x += 8) {
            uint8x8x4_t a = vld4_u8(p0 + x * 4);
            uint8x8x4_t b = vld4_u8(p1 + x * 4);
            uint8x8x4_t out;
            out.val[0] = vshrn_n_u16(vmlal_u8(vmull_u8(a.val[0], w0), b.val[0], w1), 8);
            out.val[1] = vshrn_n_u16(vmlal_u8(vmull_u8(a.val[1], w0), b.val[1], w1), 8);
            out.val[2] = vshrn_n_u16(vmlal_u8(vmull_u8(a.val[2], w0), b.val[2], w1), 8);
            out.val[3] = vdup_n_u8(255);
            vst4_u8(dst + x * 4, out);
        }
    }
#endif
    for (; x < countPixels; ++x) {
        const uint8_t* q0 = p0 + x * 4;
        const uint8_t* q1 = p1 + x * 4;
        int r = (q0[0] * weightPrev + q1[0] * weightCurr) >> 8;
        int g = (q0[1] * weightPrev + q1[1] * weightCurr) >> 8;
        int b = (q0[2] * weightPrev + q1[2] * weightCurr) >> 8;
        if (proofModeTint) {
            r = (r * 160 + tintR * 96) >> 8;
            g = (g * 160 + tintG * 96) >> 8;
            b = (b * 160 + tintB * 96) >> 8;
        }
        dst[x * 4 + 0] = static_cast<uint8_t>(r);
        dst[x * 4 + 1] = static_cast<uint8_t>(g);
        dst[x * 4 + 2] = static_cast<uint8_t>(b);
        dst[x * 4 + 3] = 255;
    }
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

    const int weightCurr = std::clamp(static_cast<int>(alpha * 256.0f + 0.5f), 0, 255);
    const int weightPrev = 255 - weightCurr;

    const int tintR = (proofColorRgb >> 16) & 0xFF;
    const int tintG = (proofColorRgb >> 8) & 0xFF;
    const int tintB = proofColorRgb & 0xFF;

    const uint16_t maxSad = static_cast<uint16_t>(blockSize * blockSize * 28);

    for (int y = 0; y < height; ++y) {
        uint8_t* dstRow = outRgba + y * strideBytes;
        const int by = std::min(y / blockSize, std::max(0, rows - 1));

        for (int bx = 0; bx < cols; ++bx) {
            const int xStart = bx * blockSize;
            const int xEnd = (bx == cols - 1) ? width : (xStart + blockSize);
            const int span = xEnd - xStart;

            int dx = 0;
            int dy = 0;
            if (hasVectors) {
                const MotionVector& mv = vectors[by * cols + bx];
                if (mv.sad <= maxSad) {
                    dx = mv.dx;
                    dy = mv.dy;
                }
            }

            if (dx == 0 && dy == 0) {
                blendBlockRowZeroMotion(
                    prevRgba + y * strideBytes + xStart * 4,
                    currRgba + y * strideBytes + xStart * 4,
                    dstRow + xStart * 4,
                    span,
                    weightPrev,
                    weightCurr,
                    proofModeTint,
                    tintR,
                    tintG,
                    tintB
                );
            } else {
                const int shiftPrevX = static_cast<int>(dx * alpha);
                const int shiftPrevY = static_cast<int>(dy * alpha);
                const int shiftCurrX = static_cast<int>(dx * (1.0f - alpha));
                const int shiftCurrY = static_cast<int>(dy * (1.0f - alpha));

                const int prevY = std::clamp(y - shiftPrevY, 0, height - 1);
                const int currY = std::clamp(y + shiftCurrY, 0, height - 1);
                const uint8_t* prevRow = prevRgba + prevY * strideBytes;
                const uint8_t* currRow = currRgba + currY * strideBytes;

                for (int x = xStart; x < xEnd; ++x) {
                    const int px = std::clamp(x - shiftPrevX, 0, width - 1);
                    const int cx = std::clamp(x + shiftCurrX, 0, width - 1);
                    const uint8_t* p0 = prevRow + px * 4;
                    const uint8_t* p1 = currRow + cx * 4;

                    int r = (p0[0] * weightPrev + p1[0] * weightCurr) >> 8;
                    int g = (p0[1] * weightPrev + p1[1] * weightCurr) >> 8;
                    int b = (p0[2] * weightPrev + p1[2] * weightCurr) >> 8;

                    if (proofModeTint) {
                        r = (r * 160 + tintR * 96) >> 8;
                        g = (g * 160 + tintG * 96) >> 8;
                        b = (b * 160 + tintB * 96) >> 8;
                    }

                    dstRow[x * 4 + 0] = static_cast<uint8_t>(r);
                    dstRow[x * 4 + 1] = static_cast<uint8_t>(g);
                    dstRow[x * 4 + 2] = static_cast<uint8_t>(b);
                    dstRow[x * 4 + 3] = 255;
                }
            }
        }
    }
}

} // namespace nexframe
