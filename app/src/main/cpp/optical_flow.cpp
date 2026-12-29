#include "nexframe_types.h"
#include <cstdlib>

namespace nexframe {

// Extract 2x downsampled luma for ultra-fast optical flow (<1ms on ARM NEON)
static void extractLumaHalf(
    const uint8_t* rgba,
    int width,
    int height,
    int strideBytes,
    std::vector<uint8_t>& outLuma,
    int& halfW,
    int& halfH
) {
    halfW = width / 2;
    halfH = height / 2;
    outLuma.resize(static_cast<size_t>(halfW) * static_cast<size_t>(halfH));

    for (int hy = 0; hy < halfH; ++hy) {
        const uint8_t* row = rgba + (hy * 2) * strideBytes;
        uint8_t* dst = outLuma.data() + hy * halfW;
        for (int hx = 0; hx < halfW; ++hx) {
            const uint8_t* p = row + (hx * 2) * 4;
            dst[hx] = static_cast<uint8_t>((77 * p[0] + 150 * p[1] + 29 * p[2]) >> 8);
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

static inline uint32_t computeBlockSad(
    const uint8_t* a,
    int strideA,
    const uint8_t* b,
    int strideB,
    int blockSize
) {
    if (blockSize == 8) {
        return computeBlockSad8x8(a, strideA, b, strideB);
    }
    if (blockSize == 4) {
        uint32_t sad = 0;
        for (int row = 0; row < 4; ++row) {
            const uint8_t* pa = a + row * strideA;
            const uint8_t* pb = b + row * strideB;
            for (int col = 0; col < 4; ++col) {
                int d = static_cast<int>(pa[col]) - static_cast<int>(pb[col]);
                sad += static_cast<uint32_t>(d < 0 ? -d : d);
            }
        }
        return sad;
    }
    return computeBlockSad8x8(a, strideA, b, strideB);
}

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
) {
    if (!prevRgba || !currRgba || width < fullBlockSize || height < fullBlockSize) {
        outVectors.clear();
        return 0;
    }

    int halfW = 0;
    int halfH = 0;
    extractLumaHalf(prevRgba, width, height, strideBytes, lumaPrev, halfW, halfH);
    extractLumaHalf(currRgba, width, height, strideBytes, lumaCurr, halfW, halfH);

    const int halfBlock = std::max(4, fullBlockSize / 2);
    const int halfRadius = std::max(2, searchRadius / 2);
    const int cols = halfW / halfBlock;
    const int rows = halfH / halfBlock;
    outVectors.resize(static_cast<size_t>(cols) * static_cast<size_t>(rows));

    int activeMotionBlocks = 0;
    const uint32_t staticThreshold = static_cast<uint32_t>(halfBlock * halfBlock * 3);

    for (int by = 0; by < rows; ++by) {
        const int py = by * halfBlock;
        for (int bx = 0; bx < cols; ++bx) {
            const int px = bx * halfBlock;
            const uint8_t* currBlock = lumaCurr.data() + py * halfW + px;

            uint32_t bestSad = computeBlockSad(
                currBlock, halfW,
                lumaPrev.data() + py * halfW + px, halfW,
                halfBlock
            );
            int bestDx = 0;
            int bestDy = 0;

            if (bestSad > staticThreshold) {
                activeMotionBlocks++;
                int cx = 0;
                int cy = 0;
                int step = std::max(1, halfRadius / 2);
                while (step >= 1) {
                    int nextCx = cx;
                    int nextCy = cy;
                    for (int dy = -step; dy <= step; dy += step) {
                        for (int dx = -step; dx <= step; dx += step) {
                            if (dx == 0 && dy == 0) continue;
                            int candDx = cx + dx;
                            int candDy = cy + dy;
                            if (std::abs(candDx) > halfRadius || std::abs(candDy) > halfRadius) continue;

                            int refX = px - candDx;
                            int refY = py - candDy;
                            if (refX < 0 || refY < 0 || refX + halfBlock > halfW || refY + halfBlock > halfH) {
                                continue;
                            }

                            uint32_t sad = computeBlockSad(
                                currBlock, halfW,
                                lumaPrev.data() + refY * halfW + refX, halfW,
                                halfBlock
                            );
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
                    step /= 2;
                }
            }

            MotionVector mv{};
            mv.dx = static_cast<int16_t>(bestDx * 2);
            mv.dy = static_cast<int16_t>(bestDy * 2);
            // Scale SAD back up roughly to full block scale for occlusion threshold
            mv.sad = static_cast<uint16_t>(std::min<uint32_t>(bestSad * 4, 65535u));
            outVectors[by * cols + bx] = mv;
        }
    }

    return activeMotionBlocks;
}

} // namespace nexframe
