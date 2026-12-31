#include "sender.hpp"

#include "reed_solomon.hpp"

#include <array>
#include <cmath>
#include <numeric>

namespace noctule {
namespace {

constexpr double kPi = 3.14159265358979323846;
constexpr float kPeak = 0.95f; // Leaves a little headroom against clipping.
constexpr double kFade = 0.15; // The share of a symbol that fades in, and out. Hard edges would click.

// One turn of a sine. Half samples are included, because the speaker plays what lies between the samples.
constexpr int kTurn = 2 * kSamplesPerFrame;
const std::array<float, kTurn> & sine() {
    static const auto table = [] {
        std::array<float, kTurn> t{};
        for (int i = 0; i < kTurn; ++i) t[i] = static_cast<float>(std::sin(2 * kPi * i / kTurn));
        return t;
    }();
    return table;
}

// All tones repeat after one frame, so this is all there is of a symbol.
using Loop = std::array<float, kTurn>;

// Tones that peak at the same time use up the speaker's range. Several sets of phases are tried, and the
// one with the lowest peak is kept, which makes every tone louder without distortion.
Loop evenLoop(const std::vector<int> & bins) {
    constexpr int kTries = 32;
    Loop best{};
    float lowest = INFINITY;
    uint32_t random = 1; // The same payload always gives the same sound.
    for (int i = 0; i < kTries; ++i) {
        Loop loop{};
        for (const int bin : bins) {
            random = random * 1664525u + 1013904223u;
            uint32_t at = random >> 16;
            for (auto & sample : loop) {
                sample += sine()[at % kTurn];
                at += static_cast<uint32_t>(bin);
            }
        }
        float peak = 0;
        for (const float sample : loop) peak = std::max(peak, std::abs(sample));
        if (peak < lowest) {
            lowest = peak;
            best = loop;
        }
    }
    for (auto & sample : best) sample *= kPeak / lowest;
    return best;
}

} // namespace

std::vector<uint8_t> withParity(const uint8_t * bytes, int size) {
    // Parity is what makes a codeword whose parity is missing complete.
    std::vector<uint8_t> code(bytes, bytes + size);
    std::vector<int> missing(static_cast<size_t>(parityOf(size)));
    std::iota(missing.begin(), missing.end(), size);
    code.resize(code.size() + missing.size());
    ReedSolomon::repair(code, parityOf(size), missing);
    return code;
}

std::vector<float> synthesise(const BurstFormat & format, const std::vector<uint8_t> & code) {
    const int bytes = static_cast<int>(code.size());
    const int length = format.framesPerSymbol * kSamplesPerFrame;
    const int fade = static_cast<int>(kFade * length);
    std::vector<float> out;
    out.reserve(static_cast<size_t>(format.symbols(bytes)) * length);
    for (int symbol = 0; symbol < format.symbols(bytes); ++symbol) {
        std::vector<int> bins;
        for (int group = 0; group < format.groups(); ++group) {
            const int at = symbol * format.bytesPerSymbol + group / 2;
            const int byte = at < bytes ? code[at] : 0;
            bins.push_back(kFirstBin + group * kTones + (byte >> (group % 2 * 4) & 15));
        }
        const auto loop = evenLoop(bins);
        for (int i = 0; i < length; ++i) {
            const int edge = std::min(i, length - 1 - i);
            const double gain = edge < fade ? 0.5 - 0.5 * std::cos(kPi * (edge + 0.5) / fade) : 1;
            out.push_back(static_cast<float>(gain) * loop[2 * (i % kSamplesPerFrame)]);
        }
    }
    return out;
}

} // namespace noctule
