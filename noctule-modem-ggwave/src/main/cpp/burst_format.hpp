#pragma once

#include <algorithm>

namespace noctule {

// How a burst is laid out, the same as in ggwave v0.4.3 with a fixed payload length.
//
// The payload and its Reed-Solomon parity are sent as half bytes, low half first. Each half byte has its
// own group of 16 neighbouring frequencies and is one tone in it. A symbol is `bytesPerSymbol` bytes
// sounding at once, for `framesPerSymbol` frames.
constexpr int kSampleRateHz = 48000;
constexpr int kSamplesPerFrame = 1024;
constexpr int kTones = 16;
constexpr int kMaxGroups = 6;
constexpr int kFirstBin = 320; // 15 kHz. Tones are kSampleRateHz / kSamplesPerFrame = 46.875 Hz apart.
constexpr int kMaxPayloadSize = 64;

struct BurstFormat {
    int framesPerSymbol;
    int bytesPerSymbol;

    int groups() const { return 2 * bytesPerSymbol; }
    int symbols(int bytes) const { return (bytes + bytesPerSymbol - 1) / bytesPerSymbol; }
};

constexpr int parityOf(int payloadSize) { return payloadSize < 4 ? 2 : std::max(4, 2 * (payloadSize / 5)); }

} // namespace noctule
