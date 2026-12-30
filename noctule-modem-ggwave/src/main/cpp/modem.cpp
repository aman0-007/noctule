#include "modem.hpp"

#include <ggwave/ggwave.h>

#include <algorithm>
#include <atomic>
#include <mutex>
#include <stdexcept>
#include <string>
#include <utility>

namespace noctule {
namespace {

struct ProfileSpec {
    ggwave_ProtocolId id;
    int framesPerTx;
};

// All profiles start at 15 kHz. The first three span 4.5 kHz, narrowband 1.5 kHz.
constexpr ProfileSpec kSpecs[kProfileCount] = {
    { GGWAVE_PROTOCOL_ULTRASOUND_NORMAL,  9 },
    { GGWAVE_PROTOCOL_ULTRASOUND_FAST,    6 },
    { GGWAVE_PROTOCOL_ULTRASOUND_FASTEST, 3 },
    { GGWAVE_PROTOCOL_CUSTOM_0,           3 },
};
constexpr int kNarrowbandFreqStart = 320; // 320 * 46.875 Hz = 15 kHz
constexpr int kNarrowbandBytesPerTx = 1;

// ggwave scales 100 to a full-scale peak. This leaves a little headroom against clipping.
constexpr int kVolume = 95;

std::atomic<int> g_liveDecoders{0};

const ProfileSpec & specOf(Profile profile) {
    const int index = static_cast<int>(profile);
    if (index < 0 || index >= kProfileCount) {
        throw std::invalid_argument("unknown profile " + std::to_string(index));
    }
    return kSpecs[index];
}

// ggwave configures instances from mutable global protocol tables, which it copies while preparing
// an instance. The lock covers setting the tables and that copy; instances are independent after it.
std::unique_ptr<GGWave> createInstance(Profile profile, int payloadSize, int operatingMode) {
    static std::mutex mutex;
    const std::lock_guard<std::mutex> lock(mutex);

    static const bool silenced = [] { GGWave::setLogFile(nullptr); return true; }();
    (void) silenced;

    if (payloadSize <= 0 || payloadSize > GGWave::kMaxLengthFixed) {
        throw std::invalid_argument("unsupported payload size " + std::to_string(payloadSize));
    }
    const ProfileSpec & spec = specOf(profile);
    for (auto * protocols : { &GGWave::Protocols::tx(), &GGWave::Protocols::rx() }) {
        if (profile == Profile::Narrowband) {
            (*protocols)[spec.id] = {
                "narrowband", kNarrowbandFreqStart, static_cast<int8_t>(spec.framesPerTx),
                kNarrowbandBytesPerTx, 1, true };
        }
        protocols->only(spec.id);
    }

    auto parameters = GGWave::getDefaultParameters();
    parameters.payloadLength = payloadSize;
    parameters.sampleRateInp = parameters.sampleRateOut = parameters.sampleRate = kSampleRateHz;
    parameters.samplesPerFrame = kSamplesPerFrame;
    parameters.sampleFormatInp = parameters.sampleFormatOut = GGWAVE_SAMPLE_FORMAT_F32;
    parameters.operatingMode = operatingMode;

    auto instance = std::make_unique<GGWave>();
    if (!instance->prepare(parameters)) throw std::runtime_error("ggwave could not be initialised");
    return instance;
}

} // namespace

std::vector<float> encode(Profile profile, const uint8_t * bytes, int size) {
    if (bytes == nullptr) throw std::invalid_argument("payload bytes must not be null");
    const auto instance = createInstance(profile, size, GGWAVE_OPERATING_MODE_TX);
    if (!instance->init(size, reinterpret_cast<const char *>(bytes), specOf(profile).id, kVolume)) {
        throw std::runtime_error("ggwave rejected the payload");
    }
    const uint32_t byteCount = instance->encode();
    if (byteCount == 0 || byteCount % sizeof(float) != 0) {
        throw std::runtime_error("ggwave produced invalid audio length");
    }
    const auto * samples = static_cast<const float *>(instance->txWaveform());
    return { samples, samples + byteCount / sizeof(float) };
}

// One ggwave instance, listening for one profile and payload size.
//
// ggwave matches a burst as soon as most of its last symbol has arrived, up to 94 ms before the
// burst ends, and then matches it again on each frame until it has scrolled past. The protocol above
// times its reply from delivery, so a payload is held until the burst is over and delivered once.
class Decoder::Channel {
public:
    Channel(Profile profile, int payloadSize)
        : m_profile(profile),
          m_framesPerTx(specOf(profile).framesPerTx),
          m_instance(createInstance(profile, payloadSize, GGWAVE_OPERATING_MODE_RX)) {}

    void processFrame(const float * frame, std::vector<Payload> & out) {
        if (!m_instance->decode(frame, kSamplesPerFrame * sizeof(float))) {
            throw std::runtime_error("ggwave could not process audio");
        }
        for (auto & match : m_matches) {
            ++match.age;
            ++match.framesSinceSeen;
        }

        GGWave::TxRxData data; // A view into the instance, valid until its next decode.
        const int size = m_instance->rxTakeData(data);
        if (size > 0) {
            std::vector<uint8_t> bytes(data.begin(), data.begin() + size);
            const auto known = std::find_if(m_matches.begin(), m_matches.end(),
                [&](const Match & match) { return match.bytes == bytes; });
            if (known != m_matches.end()) {
                known->framesSinceSeen = 0;
            } else {
                m_matches.push_back({ std::move(bytes) });
            }
        }

        // An equality test, so each match is delivered exactly once.
        const int holdFrames = (m_framesPerTx + 1) / 2;
        for (const auto & match : m_matches) {
            if (match.age == holdFrames) out.push_back({ m_profile, match.bytes });
        }
        // Outlasts the hold, and is far shorter than any burst, so genuine resends get through.
        m_matches.erase(
            std::remove_if(m_matches.begin(), m_matches.end(),
                [&](const Match & match) { return match.framesSinceSeen > m_framesPerTx; }),
            m_matches.end());
    }

    void reset() {
        // Clears the receive history without allocating or touching ggwave's global tables.
        m_instance->init(0, nullptr, specOf(m_profile).id, 0);
        m_matches.clear();
    }

private:
    struct Match {
        std::vector<uint8_t> bytes;
        int age = 0;
        int framesSinceSeen = 0;
    };

    const Profile m_profile;
    const int m_framesPerTx;
    const std::unique_ptr<GGWave> m_instance;
    std::vector<Match> m_matches;
};

Decoder::Decoder(const std::vector<Profile> & profiles, const std::vector<int> & payloadSizes) {
    if (profiles.empty() || payloadSizes.empty()) {
        throw std::invalid_argument("profiles and payloadSizes must not be empty");
    }
    std::vector<std::pair<Profile, int>> seen;
    for (const auto profile : profiles) {
        for (const int size : payloadSizes) {
            const std::pair<Profile, int> key{ profile, size };
            if (std::find(seen.begin(), seen.end(), key) != seen.end()) continue;
            seen.push_back(key);
            m_channels.push_back(std::make_unique<Channel>(profile, size));
        }
    }
    ++g_liveDecoders; // Last, because the destructor does not run if construction throws.
}

Decoder::~Decoder() { --g_liveDecoders; }

int Decoder::liveCount() { return g_liveDecoders; }

void Decoder::decode(const float * samples, size_t count, std::vector<Payload> & out) {
    // Always hand ggwave whole frames: it keeps partial input across a reset, and reports at most
    // one payload per call.
    while (count > 0) {
        const size_t n = std::min(count, m_frame.size() - m_filled);
        std::copy_n(samples, n, m_frame.begin() + m_filled);
        samples += n;
        count -= n;
        m_filled += n;
        if (m_filled == m_frame.size()) {
            m_filled = 0;
            for (auto & channel : m_channels) channel->processFrame(m_frame.data(), out);
        }
    }
}

void Decoder::reset() {
    m_filled = 0;
    for (auto & channel : m_channels) channel->reset();
}

} // namespace noctule
