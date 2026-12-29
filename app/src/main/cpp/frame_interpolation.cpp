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

/**
 * Forward-projects (splats) motion vectors from Frame B (t=1) to the intermediate time t=alpha.
 * This ensures a moving character (e.g. x=100 in A -> x=120 in B) is actually warped at x=110
 * instead of disappearing or splitting! Also records prevOccupied & currArriving for occlusion direction.
 */
static void splatVectorsToMidTime(
    const std::vector<MotionVector>& vectors,
    int cols,
    int rows,
    float alpha,
    int bgDx,
    int bgDy,
    PyramidBuffers& buf
) {
    const size_t gridCount = static_cast<size_t>(cols) * static_cast<size_t>(rows);
    buf.midVectors.assign(gridCount, MotionVector{
        static_cast<int16_t>(bgDx),
        static_cast<int16_t>(bgDy),
        0,
        1,
        0
    });
    buf.prevOccupied.assign(gridCount, 0);
    buf.currArriving.assign(gridCount, 0);

    for (int by = 0; by < rows; ++by) {
        for (int bx = 0; bx < cols; ++bx) {
            const MotionVector& mv = vectors[by * cols + bx];
            if (mv.confidence == 0) {
                buf.midVectors[by * cols + bx].confidence = 0;
                continue;
            }
            if (mv.confidence == 2) {
                // Static block: keep static lock at (bx, by)
                buf.midVectors[by * cols + bx] = mv;
                continue;
            }

            // Relative foreground motion compared to global background camera pan
            const int relMag = std::abs(mv.dx - bgDx) + std::abs(mv.dy - bgDy);
            const bool isForeground = (relMag >= 3);

            if (isForeground) {
                // Mark source in Frame A (where object left) and dest in Frame B (where object arrives)
                int prevBx = std::clamp(bx - static_cast<int>(std::round(mv.dx / 16.0f)), 0, cols - 1);
                int prevBy = std::clamp(by - static_cast<int>(std::round(mv.dy / 16.0f)), 0, rows - 1);
                buf.prevOccupied[prevBy * cols + prevBx] = 1;
                buf.currArriving[by * cols + bx] = 1;
            }

            // Target block in intermediate frame t = alpha:
            // Object is at bx in Frame B (t=1), was at bx - mv.dx/16 in Frame A (t=0).
            // At time alpha, it is at bx - (1 - alpha) * mv.dx/16.
            const float midFbx = static_cast<float>(bx) - (1.0f - alpha) * (static_cast<float>(mv.dx) / 16.0f);
            const float midFby = static_cast<float>(by) - (1.0f - alpha) * (static_cast<float>(mv.dy) / 16.0f);
            int mbx = std::clamp(static_cast<int>(std::round(midFbx)), 0, cols - 1);
            int mby = std::clamp(static_cast<int>(std::round(midFby)), 0, rows - 1);

            MotionVector& dst = buf.midVectors[mby * cols + mbx];
            const int dstRelMag = std::abs(dst.dx - bgDx) + std::abs(dst.dy - bgDy);
            // Foreground moving objects always win over background when splatting onto mid-frame
            if (relMag >= dstRelMag || dst.confidence == 0) {
                dst = mv;
            }
        }
    }
}

static inline void sampleMidVectorBilinear(
    const std::vector<MotionVector>& midVectors,
    int cols,
    int rows,
    int x,
    int y,
    float& outDx,
    float& outDy,
    bool& outOccluded,
    bool& outStatic
) {
    int cbx = std::clamp(x / 16, 0, cols - 1);
    int cby = std::clamp(y / 16, 0, rows - 1);
    const MotionVector& center = midVectors[cby * cols + cbx];
    outOccluded = (center.confidence == 0);
    outStatic = (center.confidence == 2);
    if (outStatic) {
        outDx = 0.0f;
        outDy = 0.0f;
        return;
    }

    float gx = clampF((static_cast<float>(x) - 8.0f) / 16.0f, 0.0f, static_cast<float>(cols - 1));
    float gy = clampF((static_cast<float>(y) - 8.0f) / 16.0f, 0.0f, static_cast<float>(rows - 1));

    int bx0 = static_cast<int>(gx);
    int by0 = static_cast<int>(gy);
    int bx1 = std::min(bx0 + 1, cols - 1);
    int by1 = std::min(by0 + 1, rows - 1);

    const MotionVector& v00 = midVectors[by0 * cols + bx0];
    const MotionVector& v10 = midVectors[by0 * cols + bx1];
    const MotionVector& v01 = midVectors[by1 * cols + bx0];
    const MotionVector& v11 = midVectors[by1 * cols + bx1];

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

    // Project motion field to intermediate time t = alpha
    splatVectorsToMidTime(buf.vectors, cols, rows, alpha, buf.bgDx, buf.bgDy, buf);

    const size_t totalBytes = static_cast<size_t>(height) * static_cast<size_t>(strideBytes);
    buf.hudMask.assign(static_cast<size_t>(width) * static_cast<size_t>(height), 0);
    buf.warpScratch.resize(totalBytes);

    const int consistencyThresh = (ghostProtectionLevel == 2) ? 20 : ((ghostProtectionLevel == 1) ? 28 : 40);

    const int tintR = (proofColorRgb >> 16) & 0xFF;
    const int tintG = (proofColorRgb >> 8) & 0xFF;
    const int tintB = proofColorRgb & 0xFF;

    // Pass 1: Bidirectional Motion-Compensated Pixel Warping + Static HUD Guard + Disocclusion Selection
    parallelForRows(height, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const uint8_t* prevRow = prevRgba + y * strideBytes;
            const uint8_t* currRow = currRgba + y * strideBytes;
            const uint8_t* currNextRow = currRgba + std::min(y + 1, height - 1) * strideBytes;
            uint8_t* dstRow = buf.warpScratch.data() + y * strideBytes;
            uint8_t* maskRow = buf.hudMask.data() + y * width;

            const int cby = std::clamp(y / 16, 0, rows - 1);

            for (int x = 0; x < width; ++x) {
                const uint8_t* pA0 = prevRow + x * 4;
                const uint8_t* pB0 = currRow + x * 4;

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
                bool blockStatic = false;
                sampleMidVectorBilinear(buf.midVectors, cols, rows, x, y, vx, vy, blockOccluded, blockStatic);

                const float vecMag = std::abs(vx) + std::abs(vy);

                // STATIC HUD / TEXT / MINIMAP / JOYSTICK / CORNER BUTTON PROTECTION:
                // Copy ONLY directly from newest Frame B — never warped, never blended!
                const bool isStaticHudOrUi = (rawDiff <= 18 && vecMag > 2.0f)
                                          || (rawDiff <= 15 && edge >= 30)
                                          || (blockStatic && rawDiff <= 22);

                if (isStaticHudOrUi) {
                    maskRow[x] = 1;
                    dstRow[x * 4 + 0] = pB0[0];
                    dstRow[x * 4 + 1] = pB0[1];
                    dstRow[x * 4 + 2] = pB0[2];
                    dstRow[x * 4 + 3] = 255;
                    continue;
                }

                if (blockOccluded) {
                    maskRow[x] = 1;
                    dstRow[x * 4 + 0] = pB0[0];
                    dstRow[x * 4 + 1] = pB0[1];
                    dstRow[x * 4 + 2] = pB0[2];
                    dstRow[x * 4 + 3] = 255;
                    continue;
                }

                const float ax = static_cast<float>(x) - alpha * vx;
                const float ay = static_cast<float>(y) - alpha * vy;
                const float bx = static_cast<float>(x) + (1.0f - alpha) * vx;
                const float by = static_cast<float>(y) + (1.0f - alpha) * vy;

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

                const int warpErr = std::abs(aR - bR) + std::abs(aG - bG) + std::abs(aB - bB);

                int outR, outG, outB;
                if (warpErr > consistencyThresh) {
                    // OCCLUSION / DISOCCLUSION RESOLUTION (ZERO BLENDING):
                    // If foreground object is arriving at this spot in Frame B (currArriving == 1)
                    // and not yet there at time alpha, pick background from Frame A (aR, aG, aB).
                    // Otherwise (foreground left behind in Frame A -> disoccluded), pick ONLY Frame B (bR, bG, bB).
                    const int cbx = std::clamp(x / 16, 0, cols - 1);
                    const int gridIdx = cby * cols + cbx;
                    if (buf.currArriving[gridIdx] == 1 && buf.prevOccupied[gridIdx] == 0) {
                        // Object arrives at (x,y) in B -> background at t=alpha is still uncovered in A!
                        outR = aR; outG = aG; outB = aB;
                    } else {
                        // Newly revealed area behind moving character -> take newest Frame B only!
                        outR = bR; outG = bG; outB = bB;
                    }
                } else {
                    // Coherent aligned match: pick single crisp sample closest to target alpha
                    // (avoids even 1px subpixel ghost blur; only average when virtually identical <= 12)
                    if (warpErr <= 12) {
                        outR = (aR + bR + 1) >> 1;
                        outG = (aG + bG + 1) >> 1;
                        outB = (aB + bB + 1) >> 1;
                    } else if (alpha >= 0.5f) {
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

    // Pass 2: Anti-Ghosting Edge Sharpening + Light Green Proof Mode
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

                    r = clampU8(r + (((r - avgR) * 80) >> 8));
                    g = clampU8(g + (((g - avgG) * 80) >> 8));
                    b = clampU8(b + (((b - avgB) * 80) >> 8));
                }

                if (proofModeTint) {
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
