#pragma once

#include "burst_format.hpp"

#include <array>
#include <cstdint>
#include <memory>
#include <vector>

namespace noctule {

// Hears ggwave bursts of fixed length further away than ggwave's own decoder does:
//
// - The frames of a symbol are added up with their phase, so that a tone grows faster than the noise.
//   The phase may turn steadily, because a hand that moves shifts every tone a little.
// - The least certain bytes are treated as missing, which Reed-Solomon repairs twice as well as wrong ones.
// - Bursts that could not be read are kept, and added to their repeats. Two or three weak ones together
//   often give the message.
class Receiver {
public:
    // `listener` is the index in `formats` and `sizes` of what was heard.
    struct Heard {
        int listener;
        std::vector<uint8_t> bytes;
    };

    static constexpr int kFrame = kSamplesPerFrame;
    static constexpr int kGroups = kMaxGroups;
    static constexpr int kBins = kGroups * kTones;

    // Listener i hears payloads of sizes[i] bytes in formats[i].
    Receiver(const std::vector<BurstFormat> & formats, const std::vector<int> & sizes);
    ~Receiver();

    // Analyses one frame. Adds what was completed by it to `heard`, about two frames after the burst ended.
    void process(const float * frame, std::vector<Heard> & heard);

    // Forgets the burst under way. Whole bursts that could not be read are kept for their repeats.
    void reset();

private:
    struct Frame {
        std::array<float, kBins> re, im;
        std::array<float, kBins> shares; // Of its group's energy.
    };
    struct Spectrum;
    struct Listener;
    struct Memory;

    void analyse(const float * frame);

    std::array<std::array<double, 2>, 2> m_filter{};
    std::vector<Frame> m_frames; // The latest few.
    std::vector<Spectrum> m_spectra;                    // One for each symbol length.
    std::vector<Listener> m_listeners;
    std::vector<Memory> m_memories;                     // One for each payload size.
    int64_t m_now = 0;
};

} // namespace noctule
