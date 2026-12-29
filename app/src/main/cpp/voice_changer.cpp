#include "nexframe_types.h"
#include <vector>
#include <cmath>
#include <algorithm>
#include <mutex>

namespace nexframe {

// Presets:
// 0=Normal, 1=Deep Voice, 2=Robot, 3=Girl Voice, 4=Kid Voice, 5=Monster, 6=Echo, 7=Radio
class VoiceProcessor {
public:
    static constexpr int kRingSize = 16384;
    static constexpr int kDelaySize = 24000;

    VoiceProcessor()
        : ring_(kRingSize, 0.0f),
          delayBuf_(kDelaySize, 0.0f),
          writeIdx_(0),
          readPhase_(0.0),
          delayIdx_(0),
          robotPhase_(0.0),
          lpState_(0.0f),
          hpState_(0.0f),
          hpPrevIn_(0.0f),
          bassState_(0.0f) {}

    void setParams(int preset, float pitch, float speed, float echo, float bass, int sampleRate) {
        std::lock_guard<std::mutex> lock(mu_);
        preset_ = preset;
        pitch_ = clampF(pitch, 0.5f, 2.0f);
        speed_ = clampF(speed, 0.7f, 1.5f);
        echo_ = clampF(echo, 0.0f, 1.0f);
        bass_ = clampF(bass, 0.0f, 1.0f);
        sampleRate_ = std::max(8000, sampleRate);
    }

    void processPcm16(int16_t* samples, int numSamples) {
        if (!samples || numSamples <= 0) return;
        std::lock_guard<std::mutex> lock(mu_);

        // Effective pitch multiplier from preset + slider
        float effPitch = pitch_;
        float effEcho = echo_;
        float effBass = bass_;
        bool robotMode = false;
        bool radioMode = false;

        switch (preset_) {
            case 1: effPitch *= 0.72f; effBass = std::max(effBass, 0.65f); break; // Deep Voice
            case 2: robotMode = true; break;                                   // Robot
            case 3: effPitch *= 1.38f; break;                                  // Girl Voice
            case 4: effPitch *= 1.62f; break;                                  // Kid Voice
            case 5: effPitch *= 0.58f; effBass = std::max(effBass, 0.85f); effEcho = std::max(effEcho, 0.35f); break; // Monster
            case 6: effEcho = std::max(effEcho, 0.65f); break;                 // Echo
            case 7: radioMode = true; break;                                   // Radio
            default: break;
        }

        effPitch = clampF(effPitch * (0.85f + 0.15f * speed_), 0.45f, 2.2f);
        const double step = static_cast<double>(effPitch);
        const int echoDelaySamples = std::min(kDelaySize - 1, static_cast<int>(sampleRate_ * 0.18f));
        const double robotFreq = 95.0;
        const double twoPi = 6.283185307179586;

        for (int i = 0; i < numSamples; ++i) {
            float in = static_cast<float>(samples[i]) / 32768.0f;

            // Write to granular ring buffer
            ring_[writeIdx_] = in;
            writeIdx_ = (writeIdx_ + 1) & (kRingSize - 1);

            // Dual-tap crossfaded granular pitch shifter to avoid clicks
            double rpA = readPhase_;
            double rpB = std::fmod(rpA + kRingSize * 0.5, static_cast<double>(kRingSize));

            int idxA0 = static_cast<int>(rpA) & (kRingSize - 1);
            int idxA1 = (idxA0 + 1) & (kRingSize - 1);
            float fracA = static_cast<float>(rpA - std::floor(rpA));
            float sA = ring_[idxA0] * (1.0f - fracA) + ring_[idxA1] * fracA;

            int idxB0 = static_cast<int>(rpB) & (kRingSize - 1);
            int idxB1 = (idxB0 + 1) & (kRingSize - 1);
            float fracB = static_cast<float>(rpB - std::floor(rpB));
            float sB = ring_[idxB0] * (1.0f - fracB) + ring_[idxB1] * fracB;

            // Distance from write head controls crossfade window
            double distA = std::fmod(static_cast<double>(writeIdx_) - rpA + kRingSize, static_cast<double>(kRingSize));
            float wA = static_cast<float>(0.5 - 0.5 * std::cos(twoPi * distA / kRingSize));
            float out = (preset_ == 0 && std::abs(effPitch - 1.0f) < 0.03f)
                        ? in
                        : (sA * wA + sB * (1.0f - wA));

            readPhase_ = std::fmod(readPhase_ + step, static_cast<double>(kRingSize));

            // Robot ring modulation
            if (robotMode) {
                float mod = static_cast<float>(std::sin(robotPhase_));
                robotPhase_ += twoPi * robotFreq / sampleRate_;
                if (robotPhase_ > twoPi) robotPhase_ -= twoPi;
                out = out * (0.4f + 0.6f * mod);
            }

            // Radio bandpass + soft saturation
            if (radioMode) {
                float hp = 0.92f * (hpState_ + out - hpPrevIn_);
                hpPrevIn_ = out;
                hpState_ = hp;
                lpState_ = lpState_ + 0.25f * (hp - lpState_);
                out = std::tanh(lpState_ * 2.2f) * 0.85f;
            }

            // Bass boost (1-pole low-shelf)
            if (effBass > 0.02f) {
                bassState_ = bassState_ + 0.045f * (out - bassState_);
                out += bassState_ * effBass * 1.15f;
            }

            // Echo delay line
            if (effEcho > 0.02f) {
                int readDelay = (delayIdx_ - echoDelaySamples + kDelaySize) % kDelaySize;
                float delayed = delayBuf_[readDelay];
                float mixed = out + delayed * (effEcho * 0.55f);
                delayBuf_[delayIdx_] = out + delayed * (effEcho * 0.35f);
                delayIdx_ = (delayIdx_ + 1) % kDelaySize;
                out = mixed;
            } else {
                delayBuf_[delayIdx_] = 0.0f;
                delayIdx_ = (delayIdx_ + 1) % kDelaySize;
            }

            // Soft limiter
            out = std::tanh(out);
            samples[i] = static_cast<int16_t>(std::clamp(out * 32767.0f, -32768.0f, 32767.0f));
        }
    }

private:
    std::mutex mu_;
    std::vector<float> ring_;
    std::vector<float> delayBuf_;
    int writeIdx_;
    double readPhase_;
    int delayIdx_;
    double robotPhase_;
    float lpState_;
    float hpState_;
    float hpPrevIn_;
    float bassState_;

    int preset_ = 0;
    float pitch_ = 1.0f;
    float speed_ = 1.0f;
    float echo_ = 0.0f;
    float bass_ = 0.0f;
    int sampleRate_ = 48000;
};

static VoiceProcessor gVoiceProcessor;

void setVoiceConfig(int preset, float pitch, float speed, float echo, float bass, int sampleRate) {
    gVoiceProcessor.setParams(preset, pitch, speed, echo, bass, sampleRate);
}

void processVoicePcm16(int16_t* samples, int numSamples) {
    gVoiceProcessor.processPcm16(samples, numSamples);
}

} // namespace nexframe
