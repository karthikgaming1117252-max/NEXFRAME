#include "nexframe_types.h"
#include <cstdlib>
#include <cstring>
#include <atomic>

namespace nexframe {

static float extractL0AndMeanDiff(
    const uint8_t* prevRgba,
    const uint8_t* currRgba,
    int width,
    int height,
    int strideBytes,
    std::vector<uint8_t>& l0Prev,
    std::vector<uint8_t>& l0Curr
) {
    const size_t total = static_cast<size_t>(width) * static_cast<size_t>(height);
    l0Prev.resize(total);
    l0Curr.resize(total);

    std::atomic<uint64_t> diffAccum{0};

    parallelForRows(height, [&](int y0, int y1) {
        uint64_t localDiff = 0;
        for (int y = y0; y < y1; ++y) {
            const uint8_t* pRow = prevRgba + y * strideBytes;
            const uint8_t* cRow = currRgba + y * strideBytes;
            uint8_t* dPrev = l0Prev.data() + y * width;
            uint8_t* dCurr = l0Curr.data() + y * width;
            int x = 0;
#if defined(__ARM_NEON) || defined(__aarch64__)
            uint32x4_t rowSum = vdupq_n_u32(0);
            for (; x + 8 <= width; x += 8) {
                uint8x8x4_t pa = vld4_u8(pRow + x * 4);
                uint8x8x4_t pb = vld4_u8(cRow + x * 4);

                uint16x8_t accA = vmull_u8(pa.val[0], vdup_n_u8(77));
                accA = vmlal_u8(accA, pa.val[1], vdup_n_u8(150));
                accA = vmlal_u8(accA, pa.val[2], vdup_n_u8(29));
                uint8x8_t yA = vshrn_n_u16(accA, 8);

                uint16x8_t accB = vmull_u8(pb.val[0], vdup_n_u8(77));
                accB = vmlal_u8(accB, pb.val[1], vdup_n_u8(150));
                accB = vmlal_u8(accB, pb.val[2], vdup_n_u8(29));
                uint8x8_t yB = vshrn_n_u16(accB, 8);

                vst1_u8(dPrev + x, yA);
                vst1_u8(dCurr + x, yB);

                uint16x8_t absDiff = vmovl_u8(vabd_u8(yA, yB));
                rowSum = vaddw_u16(rowSum, vget_low_u16(absDiff));
                rowSum = vaddw_u16(rowSum, vget_high_u16(absDiff));
            }
            uint64x2_t sum64 = vpaddlq_u32(rowSum);
            localDiff += vgetq_lane_u64(sum64, 0) + vgetq_lane_u64(sum64, 1);
#endif
            for (; x < width; ++x) {
                int yA = (77 * pRow[x * 4 + 0] + 150 * pRow[x * 4 + 1] + 29 * pRow[x * 4 + 2]) >> 8;
                int yB = (77 * cRow[x * 4 + 0] + 150 * cRow[x * 4 + 1] + 29 * cRow[x * 4 + 2]) >> 8;
                dPrev[x] = static_cast<uint8_t>(yA);
                dCurr[x] = static_cast<uint8_t>(yB);
                localDiff += static_cast<uint64_t>(std::abs(yA - yB));
            }
        }
        diffAccum.fetch_add(localDiff, std::memory_order_relaxed);
    });

    return static_cast<float>(diffAccum.load()) / static_cast<float>(std::max<size_t>(1, total));
}

static void downsample2xBox(
    const uint8_t* src,
    int srcW,
    int srcH,
    std::vector<uint8_t>& dst
) {
    const int dstW = srcW / 2;
    const int dstH = srcH / 2;
    dst.resize(static_cast<size_t>(dstW) * static_cast<size_t>(dstH));

    for (int y = 0; y < dstH; ++y) {
        const uint8_t* r0 = src + (y * 2) * srcW;
        const uint8_t* r1 = r0 + srcW;
        uint8_t* out = dst.data() + y * dstW;
        for (int x = 0; x < dstW; ++x) {
            int sx = x * 2;
            out[x] = static_cast<uint8_t>((r0[sx] + r0[sx + 1] + r1[sx] + r1[sx + 1] + 2) >> 2);
        }
    }
}

static inline uint32_t sad4x4(const uint8_t* a, int strideA, const uint8_t* b, int strideB) {
    uint32_t s = 0;
    for (int r = 0; r < 4; ++r) {
        const uint8_t* pa = a + r * strideA;
        const uint8_t* pb = b + r * strideB;
        for (int c = 0; c < 4; ++c) {
            s += static_cast<uint32_t>(std::abs(static_cast<int>(pa[c]) - static_cast<int>(pb[c])));
        }
    }
    return s;
}

static inline uint32_t sad8x8(const uint8_t* a, int strideA, const uint8_t* b, int strideB) {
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
    uint32_t s = 0;
    for (int r = 0; r < 8; ++r) {
        const uint8_t* pa = a + r * strideA;
        const uint8_t* pb = b + r * strideB;
        for (int c = 0; c < 8; ++c) {
            s += static_cast<uint32_t>(std::abs(static_cast<int>(pa[c]) - static_cast<int>(pb[c])));
        }
    }
    return s;
#endif
}

static inline uint32_t sad16x16(const uint8_t* a, int strideA, const uint8_t* b, int strideB) {
    return sad8x8(a, strideA, b, strideB)
         + sad8x8(a + 8, strideA, b + 8, strideB)
         + sad8x8(a + 8 * strideA, strideA, b + 8 * strideB, strideB)
         + sad8x8(a + 8 * strideA + 8, strideA, b + 8 * strideB + 8, strideB);
}

static inline int median9(int a[9]) {
    std::nth_element(a, a + 4, a + 9);
    return a[4];
}

FlowAnalysis computeHierarchicalOpticalFlow(
    const uint8_t* prevRgba,
    const uint8_t* currRgba,
    int width,
    int height,
    int strideBytes,
    int ghostProtectionLevel,
    bool lowLatencyMode,
    PyramidBuffers& buf
) {
    FlowAnalysis analysis{};
    if (!prevRgba || !currRgba || width < 32 || height < 32) {
        analysis.skipReason = 1;
        return analysis;
    }

    // 1. Extract L0 luma & check global frame difference for Static Menu / Popup / Scene Cut
    const float meanDiff = extractL0AndMeanDiff(
        prevRgba, currRgba, width, height, strideBytes,
        buf.l0Prev, buf.l0Curr
    );
    analysis.meanFrameDiff = meanDiff;

    if (meanDiff < 0.50f) {
        analysis.skipReason = 1; // Static menu / pause screen -> skip generation
        return analysis;
    }
    if (meanDiff > 36.0f) {
        analysis.skipReason = 2; // Sudden full scene cut or white popup dialog -> skip generation
        return analysis;
    }

    // 2. Build L1 (1/2) and L2 (1/4) pyramid levels
    downsample2xBox(buf.l0Prev.data(), width, height, buf.l1Prev);
    downsample2xBox(buf.l0Curr.data(), width, height, buf.l1Curr);

    const int w1 = width / 2;
    const int h1 = height / 2;
    downsample2xBox(buf.l1Prev.data(), w1, h1, buf.l2Prev);
    downsample2xBox(buf.l1Curr.data(), w1, h1, buf.l2Curr);

    const int w2 = w1 / 2;
    const int h2 = h1 / 2;

    const int cols = width / 16;
    const int rows = height / 16;
    analysis.cols = cols;
    analysis.rows = rows;

    const size_t gridCount = static_cast<size_t>(cols) * static_cast<size_t>(rows);
    if (buf.prevVectors.size() != gridCount) {
        buf.prevVectors.assign(gridCount, MotionVector{0, 0, 0, 2, 0});
    }
    buf.vectors.resize(gridCount);
    buf.tempVectors.resize(gridCount);

    const int l2Radius = lowLatencyMode ? 8 : 11; // ±32..44 px full-res search range

    // 3. Multi-threaded Hierarchical Pyramid Block Matching: L2 (4x4) -> L1 (8x8) -> L0 (16x16)
    parallelForRows(rows, [&](int by0, int by1) {
        for (int by = by0; by < by1; ++by) {
            for (int bx = 0; bx < cols; ++bx) {
                const int px0 = bx * 16;
                const int py0 = by * 16;
                const int px1 = bx * 8;
                const int py1 = by * 8;
                const int px2 = bx * 4;
                const int py2 = by * 4;

                const uint8_t* currBlk0 = buf.l0Curr.data() + py0 * width + px0;
                const uint32_t zeroSad0 = sad16x16(currBlk0, width, buf.l0Prev.data() + py0 * width + px0, width);
                if (zeroSad0 <= 16u * 16u * 2u) {
                    buf.tempVectors[by * cols + bx] = MotionVector{0, 0, static_cast<uint16_t>(zeroSad0), 2, 0};
                    continue;
                }

                // Level 2 Coarse Search
                const uint8_t* currBlk2 = buf.l2Curr.data() + py2 * w2 + px2;
                int bestDx2 = 0;
                int bestDy2 = 0;
                uint32_t bestSad2 = sad4x4(currBlk2, w2, buf.l2Prev.data() + py2 * w2 + px2, w2);

                int step = 4;
                int cx = 0;
                int cy = 0;
                while (step >= 1) {
                    int ncx = cx;
                    int ncy = cy;
                    for (int dy = -step; dy <= step; dy += step) {
                        for (int dx = -step; dx <= step; dx += step) {
                            if (dx == 0 && dy == 0) continue;
                            int candDx = cx + dx;
                            int candDy = cy + dy;
                            if (std::abs(candDx) > l2Radius || std::abs(candDy) > l2Radius) continue;

                            int refX = px2 - candDx;
                            int refY = py2 - candDy;
                            if (refX < 0 || refY < 0 || refX + 4 > w2 || refY + 4 > h2) continue;

                            uint32_t s = sad4x4(currBlk2, w2, buf.l2Prev.data() + refY * w2 + refX, w2);
                            uint32_t pen = static_cast<uint32_t>((std::abs(candDx) + std::abs(candDy)) * 2);
                            if (s + pen < bestSad2) {
                                bestSad2 = s;
                                bestDx2 = candDx;
                                bestDy2 = candDy;
                                ncx = candDx;
                                ncy = candDy;
                            }
                        }
                    }
                    cx = ncx;
                    cy = ncy;
                    if (step == 1) break;
                    step /= 2;
                }

                // Level 1 Refinement
                const uint8_t* currBlk1 = buf.l1Curr.data() + py1 * w1 + px1;
                int baseDx1 = bestDx2 * 2;
                int baseDy1 = bestDy2 * 2;
                int bestDx1 = baseDx1;
                int bestDy1 = baseDy1;
                uint32_t bestSad1 = 0x7FFFFFFFu;

                for (int dy = -2; dy <= 2; ++dy) {
                    for (int dx = -2; dx <= 2; ++dx) {
                        int candDx = baseDx1 + dx;
                        int candDy = baseDy1 + dy;
                        int refX = px1 - candDx;
                        int refY = py1 - candDy;
                        if (refX < 0 || refY < 0 || refX + 8 > w1 || refY + 8 > h1) continue;
                        uint32_t s = sad8x8(currBlk1, w1, buf.l1Prev.data() + refY * w1 + refX, w1);
                        if (s < bestSad1) {
                            bestSad1 = s;
                            bestDx1 = candDx;
                            bestDy1 = candDy;
                        }
                    }
                }

                // Level 0 Fine Refinement
                int baseDx0 = bestDx1 * 2;
                int baseDy0 = bestDy1 * 2;
                int bestDx0 = 0;
                int bestDy0 = 0;
                uint32_t bestSad0 = zeroSad0;

                for (int dy = -2; dy <= 2; ++dy) {
                    for (int dx = -2; dx <= 2; ++dx) {
                        int candDx = baseDx0 + dx;
                        int candDy = baseDy0 + dy;
                        if (candDx == 0 && candDy == 0) continue;
                        int refX = px0 - candDx;
                        int refY = py0 - candDy;
                        if (refX < 0 || refY < 0 || refX + 16 > width || refY + 16 > height) continue;

                        uint32_t s = sad16x16(currBlk0, width, buf.l0Prev.data() + refY * width + refX, width);
                        if (s + 180u < bestSad0) {
                            bestSad0 = s;
                            bestDx0 = candDx;
                            bestDy0 = candDy;
                        }
                    }
                }

                MotionVector mv{};
                mv.dx = static_cast<int16_t>(bestDx0);
                mv.dy = static_cast<int16_t>(bestDy0);
                mv.sad = static_cast<uint16_t>(std::min<uint32_t>(bestSad0, 65535u));
                mv.confidence = (bestSad0 > 16u * 16u * 18u) ? 0 : ((bestDx0 == 0 && bestDy0 == 0) ? 2 : 1);
                buf.tempVectors[by * cols + bx] = mv;
            }
        }
    });

    // 4. Spatial 3x3 Median Filter + Temporal Vector Smoothing + Dominant Background Flow
    std::atomic<uint64_t> totalMotionMag{0};
    std::atomic<uint32_t> movingBlocks{0};
    std::atomic<uint32_t> highSadBlocks{0};

    parallelForRows(rows, [&](int by0, int by1) {
        uint64_t localMag = 0;
        uint32_t localMoving = 0;
        uint32_t localHighSad = 0;

        for (int by = by0; by < by1; ++by) {
            for (int bx = 0; bx < cols; ++bx) {
                const int idx = by * cols + bx;
                MotionVector center = buf.tempVectors[idx];

                if (center.confidence == 2) {
                    buf.vectors[idx] = center;
                    continue;
                }

                int dxs[9];
                int dys[9];
                int k = 0;
                for (int oy = -1; oy <= 1; ++oy) {
                    int sy = std::clamp(by + oy, 0, rows - 1);
                    for (int ox = -1; ox <= 1; ++ox) {
                        int sx = std::clamp(bx + ox, 0, cols - 1);
                        const MotionVector& nb = buf.tempVectors[sy * cols + sx];
                        dxs[k] = nb.dx;
                        dys[k] = nb.dy;
                        k++;
                    }
                }
                int mdx = median9(dxs);
                int mdy = median9(dys);

                const MotionVector& prevMv = buf.prevVectors[idx];
                if (prevMv.confidence == 1 && (mdx * prevMv.dx + mdy * prevMv.dy) > 0) {
                    mdx = (mdx * 3 + prevMv.dx) / 4;
                    mdy = (mdy * 3 + prevMv.dy) / 4;
                }

                center.dx = static_cast<int16_t>(mdx);
                center.dy = static_cast<int16_t>(mdy);
                buf.vectors[idx] = center;

                int mag = std::abs(mdx) + std::abs(mdy);
                if (mag > 1) {
                    localMoving++;
                    localMag += static_cast<uint64_t>(mag);
                }
                if (center.confidence == 0) {
                    localHighSad++;
                }
            }
        }
        totalMotionMag.fetch_add(localMag, std::memory_order_relaxed);
        movingBlocks.fetch_add(localMoving, std::memory_order_relaxed);
        highSadBlocks.fetch_add(localHighSad, std::memory_order_relaxed);
    });

    // Compute median global background motion vector (bgDx, bgDy) across reliable blocks
    std::vector<int> allDx;
    std::vector<int> allDy;
    allDx.reserve(gridCount / 4 + 1);
    allDy.reserve(gridCount / 4 + 1);
    for (size_t i = 0; i < gridCount; i += 4) {
        if (buf.vectors[i].confidence != 0) {
            allDx.push_back(buf.vectors[i].dx);
            allDy.push_back(buf.vectors[i].dy);
        }
    }
    if (!allDx.empty()) {
        std::nth_element(allDx.begin(), allDx.begin() + allDx.size() / 2, allDx.end());
        std::nth_element(allDy.begin(), allDy.begin() + allDy.size() / 2, allDy.end());
        buf.bgDx = allDx[allDx.size() / 2];
        buf.bgDy = allDy[allDy.size() / 2];
    } else {
        buf.bgDx = 0;
        buf.bgDy = 0;
    }
    analysis.bgDx = buf.bgDx;
    analysis.bgDy = buf.bgDy;

    buf.prevVectors = buf.vectors;

    const uint32_t mvCount = movingBlocks.load();
    const uint32_t hsCount = highSadBlocks.load();
    const float avgMag = mvCount > 0 ? static_cast<float>(totalMotionMag.load()) / static_cast<float>(mvCount) : 0.0f;
    const float hsRatio = static_cast<float>(hsCount) / static_cast<float>(std::max<size_t>(1, gridCount));
    const float changedRatio = static_cast<float>(mvCount + hsCount) / static_cast<float>(std::max<size_t>(1, gridCount));

    analysis.avgMotionPx = avgMag;
    analysis.highSadRatio = hsRatio;

    // 5. Scene Cut / Popup / Fast Turn Skip Thresholds
    float maxHighSadRatio = 0.20f;
    float maxAvgMotion = 24.0f;
    if (ghostProtectionLevel == 0) { // Low
        maxHighSadRatio = 0.34f;
        maxAvgMotion = 38.0f;
    } else if (ghostProtectionLevel == 2) { // Ultra
        maxHighSadRatio = 0.11f;
        maxAvgMotion = 16.0f;
    }

    if (changedRatio < 0.015f) {
        analysis.skipReason = 1; // Static menu / screen
    } else if (hsRatio > maxHighSadRatio) {
        analysis.skipReason = 2; // Popup / dialog / scene cut -> never ghost text!
    } else if (avgMag > maxAvgMotion) {
        analysis.skipReason = 3; // Fast camera turn guard -> keep real sharp frame
    } else {
        analysis.skipReason = 0;
    }

    return analysis;
}

} // namespace nexframe
