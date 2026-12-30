#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <vector>

namespace noctule {

constexpr int kSampleRateHz = 48000;
constexpr int kSamplesPerFrame = 1024;

// Values are shared with GgwaveNative.kt.
enum class Profile : int { Robust = 0, Balanced = 1, Fast = 2, Narrowband = 3 };
constexpr int kProfileCount = 4;

struct Payload {
    Profile profile;
    std::vector<uint8_t> bytes;
};

// Thread-safe. Throws std::exception on failure.
std::vector<float> encode(Profile profile, const uint8_t * bytes, int size);

// Listens for every combination of the given profiles and payload sizes. Not thread-safe.
class Decoder {
public:
    Decoder(const std::vector<Profile> & profiles, const std::vector<int> & payloadSizes);
    ~Decoder();
    Decoder(const Decoder &) = delete;
    Decoder & operator=(const Decoder &) = delete;

    // Appends payloads completed by these samples to `out`.
    void decode(const float * samples, size_t count, std::vector<Payload> & out);
    void reset();

    // Number of decoders alive in this process, for leak tests.
    static int liveCount();

private:
    class Channel;
    std::vector<std::unique_ptr<Channel>> m_channels;
    std::array<float, kSamplesPerFrame> m_frame{};
    size_t m_filled = 0;
};

} // namespace noctule
