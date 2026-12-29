#include "nexframe_types.h"
#include <cstring>
#include <cstdlib>

namespace nexframe {

static void extractLuma(
    const uint8_t* rgba,
    int width,
    int height,
    int strideBytes,
    std::vector<uint8_t>& outLuma
) {
    outLuma.resize(static_cast<size_t>(width) * static_cast<size_t>(height));
    for (int y = 0; y < height; ++y) {
        const uint8_t* row = rgba + y * strideBytes;
        uint8_t* dst = outLuma.data() + y * width;
        int x = 0;
#if defined(__ARM_NEON) || defined(__aarch64__)
        for (; x + 8 <= width; x += 8) {
            uint8x8x4_t px = vld4_u8(row + x * 4);
            uint16x8_t acc = vmull_u8(px.val[0], vdup_n_u8(77));
            acc = vmlal_u8(acc, px.val[1], vdup_n_u8(150));
            acc = vmlal_u8(acc, px.val[2], vdup_n_u8(29));
            uint8x8_t yVal = vshrn_n_u16(acc, 8);
            vst1_u8(dst + x, yVal);
        }
#endif
        for (; x < width; ++x) {
            int r = row[x * 4 + 0];
            int g = row[x * 4 + 1];
            int b = row[x * 4 + 2];
            dst[x] = static_cast<uint8_t>((77 * r + 150 * g + 29 * b) >> 8);
        }
    }
}

static inline uint32_t computeBlockSad8x8(
    const uint8_t* a,
    int strideA,
    const uint8_t* b,
    int strideB
) {
#if defined(__ARM_NEON) || defined(__aarch64__)
    uint16x8_t sum = vdupq_n_u16(0);
    for (int row = 0; row < 8; ++row) {
        uint8x8_t va = vld1_u8(a + row * strideA);
        uint8x8_t vb = vld1_u8(b + row * strideB);
        sum = vaddw_u8(sum, vabd_u8(va, vb));
    }
    uint32x4_t sum32 = vpaddlq_u16(sum);
    uint64x2_t sum64 = vpaddlq_u32(sum32);
    return static_cast<uint32_t>(vgetq_lane_u64(sum64, 0) + vgetq_lane_u64(sum64, 1));
#else
    uint32_t sad = 0;
    for (int row = 0; row < 8; ++row) {
        const uint8_t* pa = a + row * strideA;
        const uint8_t* pb = b + row * strideB;
        for (int col = 0; col < 8; ++col) {
            int d = static_cast<int>(pa[col]) - static_cast<int>(pb[col]);
            sad += static_cast<uint32_t>(d < 0 ? -d : d);
        }
    }
    return sad;
#endif
}

static inline uint32_t computeBlockSadGeneric(
    const uint8_t* a,
    int strideA,
    const uint8_t* b,
    int strideB,
    int blockSize
) {
    if (blockSize == 8) {
        return computeBlockSad8x8(a, strideA, b, strideB);
    }
    if (blockSize == 16) {
        return computeBlockSad8x8(a, strideA, b, strideB)
             + computeBlockSad8x8(a + 8, strideA, b + 8, strideB)
             + computeBlockSad8x8(a + 8 * strideA, strideA, b + 8 * strideB, strideB)
             + computeBlockSad8x8(a + 8 * strideA + 8, strideA, b + 8 * strideB + 8, strideB);
    }
    uint32_t sad = 0;
    for (int row = 0; row < blockSize; ++row) {
        const uint8_t* pa = a + row * strideA;
        const uint8_t* pb = b + row * strideB;
        for (int col = 0; col < blockSize; ++col) {
            int d = static_cast<int>(pa[col]) - static_cast<int>(pb[col]);
            sad += static_cast<uint32_t>(d < 0 ? -d : d);
        }
    }
    return sad;
}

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
) {
    if (!prevRgba || !currRgba || width < blockSize || height < blockSize) {
        outVectors.clear();
        return;
    }

    extractLuma(prevRgba, width, height, strideBytes, lumaPrev);
    extractLuma(currRgba, width, height, strideBytes, lumaCurr);

    const int cols = width / blockSize;
    const int rows = height / blockSize;
    outVectors.resize(static_cast<size_t>(cols) * static_cast<size_t>(rows));

    // Three-step / diamond search with zero-motion early exit
    for (int by = 0; by < rows; ++by) {
        const int py = by * blockSize;
        for (int bx = 0; bx < cols; ++bx) {
            const int px = bx * blockSize;
            const uint8_t* currBlock = lumaCurr.data() + py * width + px;

            // Check (0, 0) first for static HUD / UI / background regions
            uint32_t bestSad = computeBlockSadGeneric(
                currBlock, width,
                lumaPrev.data() + py * width + px, width,
                blockSize
            );
            int bestDx = 0;
            int bestDy = 0;

            const uint32_t earlyExitThreshold = static_cast<uint32_t>(blockSize * blockSize * 2);
            if (bestSad > earlyExitThreshold) {
                // Coarse step search (step = 4, then 2, then 1)
                int cx = 0;
                int cy = 0;
                int step = std::max(1, searchRadius / 2);
                while (step >= 1) {
                    int nextCx = cx;
                    int nextCy = cy;
                    for (int dy = -step; dy <= step; dy += step) {
                        for (int dx = -step; dx <= step; dx += step) {
                            if (dx == 0 && dy == 0) continue;
                            int candDx = cx + dx;
                            int candDy = cy + dy;
                            if (std::abs(candDx) > searchRadius || std::abs(candDy) > searchRadius) continue;

                            int refX = px - candDx;
                            int refY = py - candDy;
                            if (refX < 0 || refY < 0 || refX + blockSize > width || refY + blockSize > height) {
                                continue;
                            }

                            uint32_t sad = computeBlockSadGeneric(
                                currBlock, width,
                                lumaPrev.data() + refY * width + refX, width,
                                blockSize
                            );
                            // Slight penalty for large motion vectors to prefer smooth coherent flow
                            uint32_t penalty = static_cast<uint32_t>((std::abs(candDx) + std::abs(candDy)) * 2);
                            if (sad + penalty < bestSad) {
                                bestSad = sad;
                                bestDx = candDx;
                                bestDy = candDy;
                                nextCx = candDx;
                                nextCy = candDy;
                            }
                        }
                    }
                    cx = nextCx;
                    cy = nextCy;
                    if (step == 1) break;
                    step = step / 2;
                }
            }

            MotionVector mv{};
            mv.dx = static_cast<int16_t>(bestDx);
            mv.dy = static_cast<int16_t>(bestDy);
            mv.sad = static_cast<uint16_t>(std::min<uint32_t>(bestSad, 65535u));
            outVectors[by * cols + bx] = mv;
        }
    }
}

} // namespace nexframe
