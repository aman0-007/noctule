#include "modem.hpp"

#include "sender.hpp"

#include <algorithm>
#include <atomic>
#include <stdexcept>
#include <string>
#include <utility>

namespace noctule {
namespace {

// ggwave's three ultrasound speeds, and a narrow one. By Profile.
constexpr BurstFormat kFormats[kProfileCount] = { { 9, 3 }, { 6, 3 }, { 3, 3 }, { 3, 1 } };

std::atomic<int> g_liveDecoders{0};

const BurstFormat & formatOf(Profile profile) {
    const int index = static_cast<int>(profile);
    if (index < 0 || index >= kProfileCount) {
        throw std::invalid_argument("unknown profile " + std::to_string(index));
    }
    return kFormats[index];
}

void requirePayloadSize(int size) {
    if (size <= 0 || size > kMaxPayloadSize) {
        throw std::invalid_argument("unsupported payload size " + std::to_string(size));
    }
}

} // namespace

std::vector<float> encode(Profile profile, const uint8_t * bytes, int size) {
    if (bytes == nullptr) throw std::invalid_argument("payload bytes must not be null");
    requirePayloadSize(size);
    return synthesise(formatOf(profile), withParity(bytes, size));
}

Decoder::Decoder(const std::vector<Profile> & profiles, const std::vector<int> & payloadSizes) {
    if (profiles.empty() || payloadSizes.empty()) {
        throw std::invalid_argument("profiles and payloadSizes must not be empty");
    }
    std::vector<BurstFormat> formats;
    std::vector<int> sizes;
    for (const auto profile : profiles) {
        const auto & format = formatOf(profile);
        for (const int size : payloadSizes) {
            requirePayloadSize(size);
            const std::pair<Profile, int> key{ profile, size };
            if (std::find(m_listeners.begin(), m_listeners.end(), key) != m_listeners.end()) continue;
            m_listeners.push_back(key);
            formats.push_back(format);
            sizes.push_back(size);
        }
    }
    m_receiver = std::make_unique<Receiver>(formats, sizes);
    ++g_liveDecoders; // Last, because the destructor does not run if construction throws.
}

Decoder::~Decoder() { --g_liveDecoders; }

int Decoder::liveCount() { return g_liveDecoders; }

void Decoder::decode(const float * samples, size_t count, std::vector<Payload> & out) {
    while (count > 0) {
        const size_t n = std::min(count, m_frame.size() - m_filled);
        std::copy_n(samples, n, m_frame.begin() + m_filled);
        samples += n;
        count -= n;
        m_filled += n;
        if (m_filled == m_frame.size()) {
            m_filled = 0;
            std::vector<Receiver::Heard> heard;
            m_receiver->process(m_frame.data(), heard);
            for (auto & it : heard) out.push_back({ m_listeners[it.listener].first, std::move(it.bytes) });
        }
    }
}

void Decoder::reset() {
    m_filled = 0;
    m_receiver->reset();
}

} // namespace noctule
