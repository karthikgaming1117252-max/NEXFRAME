#include "nexframe_types.h"
#include <cstring>
#include <array>

namespace nexframe {

static inline int lumaFast(const uint8_t* p) {
    return (77 * p[0] + 150 * p[1] + 29 * p[2]) >> 8;
}

void applyRadixPipeline(
    uint8_t* rgba,
    uint8_t* scratchRgba,
    int width,
    int height,
    int strideBytes,
    const RadixConfig& cfg,
    const std::vector<MotionVector>* vectors,
    int blockSize
) {
    if (!rgba || !scratchRgba || width < 4 || height < 4) return;

    const size_t totalBytes = static_cast<size_t>(height) * static_cast<size_t>(strideBytes);

    // 1. Spatial pass (AI Upscale Sharpness + Texture Boost + Anti-Aliasing + Motion Blur)
    const bool needsSpatial = cfg.aiUpscale || cfg.antiAliasing || cfg.textureBoost ||
                              cfg.sharpness > 1.0f || cfg.motionBlur > 1.0f;
    if (needsSpatial) {
        std::memcpy(scratchRgba, rgba, totalBytes);

        float sharpStrength = clampF(cfg.sharpness / 100.0f, 0.0f, 1.0f);
        if (cfg.aiUpscale) sharpStrength = std::max(sharpStrength, 0.35f);
        if (cfg.textureBoost) sharpStrength = std::min(1.0f, sharpStrength + 0.20f);
        const int sharpFixed = static_cast<int>(sharpStrength * 160.0f); // 0..160 (fixed /256)

        const float blurFactor = clampF(cfg.motionBlur / 100.0f, 0.0f, 1.0f);
        const int cols = width / std::max(1, blockSize);
        const int rows = height / std::max(1, blockSize);
        const bool hasFlow = (vectors != nullptr && vectors->size() == static_cast<size_t>(cols) * static_cast<size_t>(rows));

        for (int y = 1; y < height - 1; ++y) {
            const uint8_t* rowUp = scratchRgba + (y - 1) * strideBytes;
            const uint8_t* rowMid = scratchRgba + y * strideBytes;
            const uint8_t* rowDn = scratchRgba + (y + 1) * strideBytes;
            uint8_t* dstRow = rgba + y * strideBytes;

            for (int x = 1; x < width - 1; ++x) {
                const uint8_t* c = rowMid + x * 4;
                const uint8_t* l = rowMid + (x - 1) * 4;
                const uint8_t* r = rowMid + (x + 1) * 4;
                const uint8_t* u = rowUp + x * 4;
                const uint8_t* d = rowDn + x * 4;

                int outR = c[0];
                int outG = c[1];
                int outB = c[2];

                // Anti-aliasing: detect high-contrast diagonal/staircase edges and smooth lightly
                if (cfg.antiAliasing) {
                    int lc = lumaFast(c);
                    int ll = lumaFast(l);
                    int lr = lumaFast(r);
                    int lu = lumaFast(u);
                    int ld = lumaFast(d);
                    int edgeH = std::abs(ll - lr);
                    int edgeV = std::abs(lu - ld);
                    int maxDiff = std::max(std::abs(lc - ll), std::max(std::abs(lc - lr), std::max(std::abs(lc - lu), std::abs(lc - ld))));
                    if (maxDiff > 24 && std::abs(edgeH - edgeV) > 12) {
                        outR = (outR * 2 + l[0] + r[0] + u[0] + d[0]) / 6;
                        outG = (outG * 2 + l[1] + r[1] + u[1] + d[1]) / 6;
                        outB = (outB * 2 + l[2] + r[2] + u[2] + d[2]) / 6;
                    }
                }

                // AI Upscaling / Edge-Directed Unsharp Mask + Texture Micro-Contrast
                if (sharpFixed > 0) {
                    int avgR = (l[0] + r[0] + u[0] + d[0]) >> 2;
                    int avgG = (l[1] + r[1] + u[1] + d[1]) >> 2;
                    int avgB = (l[2] + r[2] + u[2] + d[2]) >> 2;

                    int detailR = outR - avgR;
                    int detailG = outG - avgG;
                    int detailB = outB - avgB;

                    outR += (detailR * sharpFixed) >> 8;
                    outG += (detailG * sharpFixed) >> 8;
                    outB += (detailB * sharpFixed) >> 8;
                }

                // Motion Blur along optical flow vectors
                if (blurFactor > 0.02f && hasFlow) {
                    int bx = std::min(x / blockSize, cols - 1);
                    int by = std::min(y / blockSize, rows - 1);
                    const MotionVector& mv = (*vectors)[by * cols + bx];
                    if (mv.dx != 0 || mv.dy != 0) {
                        int sx = std::clamp(x - static_cast<int>(mv.dx * blurFactor * 0.5f), 0, width - 1);
                        int sy = std::clamp(y - static_cast<int>(mv.dy * blurFactor * 0.5f), 0, height - 1);
                        const uint8_t* trail = scratchRgba + sy * strideBytes + sx * 4;
                        int bw = static_cast<int>(blurFactor * 110.0f);
                        outR = (outR * (256 - bw) + trail[0] * bw) >> 8;
                        outG = (outG * (256 - bw) + trail[1] * bw) >> 8;
                        outB = (outB * (256 - bw) + trail[2] * bw) >> 8;
                    }
                }

                dstRow[x * 4 + 0] = clampU8(outR);
                dstRow[x * 4 + 1] = clampU8(outG);
                dstRow[x * 4 + 2] = clampU8(outB);
            }
        }
    }

    // 2. Color Engine + Contrast + Gamma + Saturation + Eye Protection LUT pass
    float satMult = clampF(cfg.saturation / 50.0f, 0.0f, 2.0f);
    float contrastMult = clampF(cfg.contrast / 50.0f, 0.4f, 1.8f);
    float gammaVal = clampF(0.5f + (cfg.gamma / 50.0f) * 0.5f, 0.5f, 1.8f);
    float blackCrush = 0.0f;
    float hdrLift = 1.0f;

    switch (cfg.colorMode) {
        case 1: // Colorful
            satMult *= 1.28f;
            contrastMult *= 1.08f;
            break;
        case 2: // Vivid
            satMult *= 1.45f;
            contrastMult *= 1.18f;
            break;
        case 3: // AMOLED Black
            blackCrush = 14.0f;
            contrastMult *= 1.22f;
            satMult *= 1.12f;
            break;
        case 4: // HDR Boost
            hdrLift = 1.15f;
            contrastMult *= 1.14f;
            satMult *= 1.20f;
            break;
        default:
            break;
    }

    // Precompute 256-entry tone curve LUT (Gamma + Contrast + AMOLED Black + HDR Lift)
    std::array<uint8_t, 256> toneLut{};
    const float invGamma = 1.0f / gammaVal;
    for (int i = 0; i < 256; ++i) {
        float v = static_cast<float>(i);
        if (blackCrush > 0.0f && v < blackCrush) {
            v = 0.0f;
        }
        v = std::pow(clampF(v / 255.0f, 0.0f, 1.0f), invGamma) * 255.0f;
        v = (v - 128.0f) * contrastMult + 128.0f;
        if (hdrLift > 1.0f && v > 128.0f) {
            v = 128.0f + (v - 128.0f) * hdrLift;
        }
        toneLut[i] = clampU8(static_cast<int>(v + 0.5f));
    }

    const float eyeWarmth = clampF(cfg.eyeProtection / 100.0f, 0.0f, 1.0f);
    const float nightDim = cfg.nightMode ? 0.78f : 1.0f;
    const float blueScale = (1.0f - eyeWarmth * 0.42f) * nightDim;
    const float greenScale = (1.0f - eyeWarmth * 0.12f) * nightDim;
    const float redScale = nightDim;

    const bool skipColorPass = (cfg.colorMode == 0 &&
                                std::abs(satMult - 1.0f) < 0.02f &&
                                std::abs(contrastMult - 1.0f) < 0.02f &&
                                std::abs(gammaVal - 1.0f) < 0.02f &&
                                eyeWarmth < 0.02f && !cfg.nightMode);
    if (skipColorPass) return;

    const int satFixed = static_cast<int>(satMult * 256.0f);
    const int rScaleFixed = static_cast<int>(redScale * 256.0f);
    const int gScaleFixed = static_cast<int>(greenScale * 256.0f);
    const int bScaleFixed = static_cast<int>(blueScale * 256.0f);

    for (int y = 0; y < height; ++y) {
        uint8_t* row = rgba + y * strideBytes;
        for (int x = 0; x < width; ++x) {
            int r = toneLut[row[x * 4 + 0]];
            int g = toneLut[row[x * 4 + 1]];
            int b = toneLut[row[x * 4 + 2]];

            if (satFixed != 256) {
                int lum = (77 * r + 150 * g + 29 * b) >> 8;
                r = lum + (((r - lum) * satFixed) >> 8);
                g = lum + (((g - lum) * satFixed) >> 8);
                b = lum + (((b - lum) * satFixed) >> 8);
            }

            if (rScaleFixed != 256 || gScaleFixed != 256 || bScaleFixed != 256) {
                r = (r * rScaleFixed) >> 8;
                g = (g * gScaleFixed) >> 8;
                b = (b * bScaleFixed) >> 8;
            }

            row[x * 4 + 0] = clampU8(r);
            row[x * 4 + 1] = clampU8(g);
            row[x * 4 + 2] = clampU8(b);
        }
    }
}

} // namespace nexframe
