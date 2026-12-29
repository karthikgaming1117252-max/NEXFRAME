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

static inline void sampleBilinearRgba(
    const uint8_t* img,
    int width,
    int height,
    int strideBytes,
    float fx,
    float fy,
    int& outR,
    int& outG,
    int& outB
) {
    float cx = clampF(fx, 0.0f, static_cast<float>(width - 1));
    float cy = clampF(fy, 0.0f, static_cast<float>(height - 1));
    int x0 = static_cast<int>(cx);
    int y0 = static_cast<int>(cy);
    int x1 = std::min(x0 + 1, width - 1);
    int y1 = std::min(y0 + 1, height - 1);

    int wx = static_cast<int>((cx - x0) * 256.0f);
    int wy = static_cast<int>((cy - y0) * 256.0f);
    int iwx = 256 - wx;
    int iwy = 256 - wy;

    const uint8_t* p00 = img + y0 * strideBytes + x0 * 4;
    const uint8_t* p10 = img + y0 * strideBytes + x1 * 4;
    const uint8_t* p01 = img + y1 * strideBytes + x0 * 4;
    const uint8_t* p11 = img + y1 * strideBytes + x1 * 4;

    int w00 = (iwx * iwy) >> 8;
    int w10 = (wx * iwy) >> 8;
    int w01 = (iwx * wy) >> 8;
    int w11 = 256 - w00 - w10 - w01;

    outR = (p00[0] * w00 + p10[0] * w10 + p01[0] * w01 + p11[0] * w11) >> 8;
    outG = (p00[1] * w00 + p10[1] * w10 + p01[1] * w01 + p11[1] * w11) >> 8;
    outB = (p00[2] * w00 + p10[2] * w10 + p01[2] * w01 + p11[2] * w11) >> 8;
}

static inline void sampleMotionVectorBilinear(
    const std::vector<MotionVector>& vectors,
    int cols,
    int rows,
    int x,
    int y,
    float& outDx,
    float& outDy,
    bool& outOccluded
) {
    float gx = clampF((static_cast<float>(x) - 8.0f) / 16.0f, 0.0f, static_cast<float>(cols - 1));
    float gy = clampF((static_cast<float>(y) - 8.0f) / 16.0f, 0.0f, static_cast<float>(rows - 1));

    int bx0 = static_cast<int>(gx);
    int by0 = static_cast<int>(gy);
    int bx1 = std::min(bx0 + 1, cols - 1);
    int by1 = std::min(by0 + 1, rows - 1);

    const MotionVector& v00 = vectors[by0 * cols + bx0];
    const MotionVector& v10 = vectors[by0 * cols + bx1];
    const MotionVector& v01 = vectors[by1 * cols + bx0];
    const MotionVector& v11 = vectors[by1 * cols + bx1];

    // If center block is occluded/low-confidence, flag occlusion cleanly
    int cbx = std::clamp(x / 16, 0, cols - 1);
    int cby = std::clamp(y / 16, 0, rows - 1);
    const MotionVector& center = vectors[cby * cols + cbx];
    outOccluded = (center.confidence == 0);
    if (center.confidence == 2) {
        outDx = 0.0f;
        outDy = 0.0f;
        return;
    }

    float wx = gx - bx0;
    float wy = gy - by0;
    float w00 = (1.0f - wx) * (1.0f - wy);
    float w10 = wx * (1.0f - wy);
    float w01 = (1.0f - wx) * wy;
    float w11 = wx * wy;

    outDx = v00.dx * w00 + v10.dx * w10 + v01.dx * w01 + v11.dx * w11;
    outDy = v00.dy * w00 + v10.dy * w10 + v01.dy * w01 + v11.dy * w11;
}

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
) {
    if (!prevRgba || !currRgba || !outRgba || width < 16 || height < 16) return;

    alpha = clampF(alpha, 0.0f, 1.0f);
    const int cols = width / 16;
    const int rows = height / 16;
    if (buf.vectors.size() != static_cast<size_t>(cols) * static_cast<size_t>(rows)) {
        std::memcpy(outRgba, currRgba, static_cast<size_t>(height) * static_cast<size_t>(strideBytes));
        return;
    }

    const size_t totalBytes = static_cast<size_t>(height) * static_cast<size_t>(strideBytes);
    buf.hudMask.assign(static_cast<size_t>(width) * static_cast<size_t>(height), 0);
    buf.warpScratch.resize(totalBytes);

    // Tighter occlusion consistency threshold for higher Ghosting Protection
    const int consistencyThresh = (ghostProtectionLevel == 2) ? 24 : ((ghostProtectionLevel == 1) ? 34 : 48);

    const int tintR = (proofColorRgb >> 16) & 0xFF;
    const int tintG = (proofColorRgb >> 8) & 0xFF;
    const int tintB = proofColorRgb & 0xFF;

    // Pass 1: Motion-Compensated Warping + Static HUD Mask + Occlusion Winner-Take-All (NO 50/50 alpha blend)
    parallelForRows(height, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const uint8_t* prevRow = prevRgba + y * strideBytes;
            const uint8_t* currRow = currRgba + y * strideBytes;
            const uint8_t* currNextRow = currRgba + std::min(y + 1, height - 1) * strideBytes;
            uint8_t* dstRow = buf.warpScratch.data() + y * strideBytes;
            uint8_t* maskRow = buf.hudMask.data() + y * width;

            for (int x = 0; x < width; ++x) {
                const uint8_t* pA0 = prevRow + x * 4;
                const uint8_t* pB0 = currRow + x * 4;

                // Measure direct frame difference & local sharpness for Static HUD / UI / Text detection
                const int rawDiff = std::abs(static_cast<int>(pA0[0]) - static_cast<int>(pB0[0]))
                                  + std::abs(static_cast<int>(pA0[1]) - static_cast<int>(pB0[1]))
                                  + std::abs(static_cast<int>(pA0[2]) - static_cast<int>(pB0[2]));

                const uint8_t* pRight = currRow + std::min(x + 1, width - 1) * 4;
                const uint8_t* pDown = currNextRow + x * 4;
                const int edge = std::abs(static_cast<int>(pB0[0]) - static_cast<int>(pRight[0]))
                               + std::abs(static_cast<int>(pB0[1]) - static_cast<int>(pRight[1]))
                               + std::abs(static_cast<int>(pB0[0]) - static_cast<int>(pDown[0]))
                               + std::abs(static_cast<int>(pB0[1]) - static_cast<int>(pDown[1]));

                float vx = 0.0f;
                float vy = 0.0f;
                bool blockOccluded = false;
                sampleMotionVectorBilinear(buf.vectors, cols, rows, x, y, vx, vy, blockOccluded);

                const float vecMag = std::abs(vx) + std::abs(vy);

                // STATIC HUD / TEXT / UI PROTECTION:
                // If pixel did not move between A & B while neighboring world moved, or it's crisp static text/corner UI,
                // copy ONLY from newest Frame B directly — zero warp, zero blend!
                const bool isStaticHudOrBg = (rawDiff <= 18 && vecMag > 2.5f)
                                          || (rawDiff <= 14 && edge >= 36)
                                          || (vecMag < 0.75f && rawDiff <= 22);

                if (isStaticHudOrBg) {
                    maskRow[x] = 1;
                    dstRow[x * 4 + 0] = pB0[0];
                    dstRow[x * 4 + 1] = pB0[1];
                    dstRow[x * 4 + 2] = pB0[2];
                    dstRow[x * 4 + 3] = 255;
                    continue;
                }

                // Occluded block -> take newest Frame B only (never blend old Frame A ghost)
                if (blockOccluded) {
                    maskRow[x] = 1;
                    dstRow[x * 4 + 0] = pB0[0];
                    dstRow[x * 4 + 1] = pB0[1];
                    dstRow[x * 4 + 2] = pB0[2];
                    dstRow[x * 4 + 3] = 255;
                    continue;
                }

                // Motion-compensated warp coordinates:
                // Warp Frame A forward by +alpha*V (lookup at x - alpha*V)
                // Warp Frame B backward by -(1-alpha)*V (lookup at x + (1-alpha)*V)
                const float ax = static_cast<float>(x) - alpha * vx;
                const float ay = static_cast<float>(y) - alpha * vy;
                const float bx = static_cast<float>(x) + (1.0f - alpha) * vx;
                const float by = static_cast<float>(y) + (1.0f - alpha) * vy;

                // Bounds check for camera pan borders (hole -> take Frame B, never Frame A)
                if (ax < 0.0f || ax >= static_cast<float>(width - 1) ||
                    ay < 0.0f || ay >= static_cast<float>(height - 1) ||
                    bx < 0.0f || bx >= static_cast<float>(width - 1) ||
                    by < 0.0f || by >= static_cast<float>(height - 1)) {
                    dstRow[x * 4 + 0] = pB0[0];
                    dstRow[x * 4 + 1] = pB0[1];
                    dstRow[x * 4 + 2] = pB0[2];
                    dstRow[x * 4 + 3] = 255;
                    continue;
                }

                int aR, aG, aB, bR, bG, bB;
                sampleBilinearRgba(prevRgba, width, height, strideBytes, ax, ay, aR, aG, aB);
                sampleBilinearRgba(currRgba, width, height, strideBytes, bx, by, bR, bG, bB);

                // Occlusion consistency check between warped A and warped B
                const int warpErr = std::abs(aR - bR) + std::abs(aG - bG) + std::abs(aB - bB);

                int outR, outG, outB;
                if (warpErr > consistencyThresh) {
                    // OCCLUDED PIXEL: Warped A and Warped B disagree (e.g. character moved exposing wall).
                    // Take ONLY Frame B (newest frame), NEVER blend!
                    outR = bR;
                    outG = bG;
                    outB = bB;
                } else if (warpErr <= 18) {
                    // Exact aligned match on same surface -> sub-pixel coherent alignment
                    outR = (aR + bR + 1) >> 1;
                    outG = (aG + bG + 1) >> 1;
                    outB = (aB + bB + 1) >> 1;
                } else {
                    // Sharp single-winner pick closest to target timestamp (prevents any subpixel blur)
                    if (alpha >= 0.5f) {
                        outR = bR; outG = bG; outB = bB;
                    } else {
                        outR = aR; outG = aG; outB = aB;
                    }
                }

                dstRow[x * 4 + 0] = static_cast<uint8_t>(outR);
                dstRow[x * 4 + 1] = static_cast<uint8_t>(outG);
                dstRow[x * 4 + 2] = static_cast<uint8_t>(outB);
                dstRow[x * 4 + 3] = 255;
            }
        }
    });

    // Pass 2: Anti-Ghosting Edge Sharpening on warped game world + Light Green Proof Mode tint
    // Static HUD pixels (hudMask == 1) are copied untouched for 100% crisp text/icons.
    parallelForRows(height, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const uint8_t* srcRow = buf.warpScratch.data() + y * strideBytes;
            const uint8_t* upRow = buf.warpScratch.data() + std::max(0, y - 1) * strideBytes;
            const uint8_t* dnRow = buf.warpScratch.data() + std::min(height - 1, y + 1) * strideBytes;
            const uint8_t* maskRow = buf.hudMask.data() + y * width;
            uint8_t* outRow = outRgba + y * strideBytes;

            for (int x = 0; x < width; ++x) {
                const uint8_t* c = srcRow + x * 4;
                int r = c[0];
                int g = c[1];
                int b = c[2];

                if (maskRow[x] == 0 && x > 0 && x < width - 1 && y > 0 && y < height - 1) {
                    const uint8_t* l = srcRow + (x - 1) * 4;
                    const uint8_t* ri = srcRow + (x + 1) * 4;
                    const uint8_t* u = upRow + x * 4;
                    const uint8_t* d = dnRow + x * 4;

                    int avgR = (l[0] + ri[0] + u[0] + d[0]) >> 2;
                    int avgG = (l[1] + ri[1] + u[1] + d[1]) >> 2;
                    int avgB = (l[2] + ri[2] + u[2] + d[2]) >> 2;

                    // Crisp anti-blur edge restoration (~30%)
                    r = clampU8(r + (((r - avgR) * 76) >> 8));
                    g = clampU8(g + (((g - avgG) * 76) >> 8));
                    b = clampU8(b + (((b - avgB) * 76) >> 8));
                }

                if (proofModeTint) {
                    // Light Green Proof Mode on generated frame
                    r = (r * 190 + tintR * 66) >> 8;
                    g = (g * 190 + tintG * 66) >> 8;
                    b = (b * 190 + tintB * 66) >> 8;
                }

                outRow[x * 4 + 0] = static_cast<uint8_t>(r);
                outRow[x * 4 + 1] = static_cast<uint8_t>(g);
                outRow[x * 4 + 2] = static_cast<uint8_t>(b);
                outRow[x * 4 + 3] = 255;
            }
        }
    });
}

} // namespace nexframe
