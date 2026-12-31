#include "receiver.hpp"

#include "reed_solomon.hpp"

#include <algorithm>
#include <cmath>
#include <numeric>

namespace noctule {
namespace {

constexpr int kLongestSymbol = 9;
constexpr double kPi = 3.14159265358979323846;

// Speeds that are tried for each symbol, as a share of the speed of sound: up to about 0.4 m/s.
constexpr std::array<double, 7> kDrifts = { 0, -0.0004, 0.0004, -0.0008, 0.0008, -0.0012, 0.0012 };

// The largest share in a group when there is only noise, measured for each symbol length.
struct Noise {
    float mean, deviation;
};
Noise noiseOf(int framesPerSymbol) {
    if (framesPerSymbol >= 9) return { 0.165f, 0.040f };
    if (framesPerSymbol >= 6) return { 0.172f, 0.042f };
    return { 0.192f, 0.049f };
}

// How far a burst must stand out from noise, in standard deviations.
constexpr float kNoticeable = 3.0f;
constexpr float kClear = 4.5f;
constexpr float kAlike = 4.0f; // For two bursts to count as copies of one message.

constexpr size_t kKeptBursts = 6;
constexpr size_t kGuesses = 3; // The end of a weak burst is uncertain, so the likeliest few are kept.
constexpr int64_t kKeepFrames = 30 * kSampleRateHz / Receiver::kFrame;
constexpr int kDeliveryDelay = 2;

// The last two bytes of every Noctule frame are the CRC-16/CCITT-FALSE of the others.
bool passesChecksum(const std::vector<uint8_t> & bytes) {
    unsigned crc = 0xFFFF;
    for (const auto byte : bytes) {
        crc ^= static_cast<unsigned>(byte) << 8;
        for (int bit = 0; bit < 8; ++bit) crc = (crc << 1 ^ (crc & 0x8000 ? 0x1021 : 0)) & 0xFFFF;
    }
    return crc == 0; // As it is when the checksum itself is included.
}

using Bins = std::array<float, Receiver::kBins>;

// Turns energies into shares: each group adds up to 1.
void toShares(Bins & bins) {
    for (auto group = bins.begin(); group != bins.end(); group += kTones) {
        const float sum = std::accumulate(group, group + kTones, 0.0f);
        if (sum > 0) std::for_each(group, group + kTones, [&](float & bin) { bin /= sum; });
    }
}

// The largest share in each group.
std::array<float, Receiver::kGroups> bestShares(const Bins & shares) {
    std::array<float, Receiver::kGroups> best;
    for (int g = 0; g < Receiver::kGroups; ++g) {
        const auto group = shares.begin() + g * kTones;
        best[g] = *std::max_element(group, group + kTones);
    }
    return best;
}

// e^(-2 pi i n / 1024)
const std::array<float, 2 * Receiver::kFrame> & turns() {
    static const auto table = [] {
        std::array<float, 2 * Receiver::kFrame> t{};
        for (int n = 0; n < Receiver::kFrame; ++n) {
            t[2 * n] = static_cast<float>(std::cos(2 * kPi * n / Receiver::kFrame));
            t[2 * n + 1] = static_cast<float>(-std::sin(2 * kPi * n / Receiver::kFrame));
        }
        return t;
    }();
    return table;
}

} // namespace

// For each of the latest frames: how strong each tone was in the symbol that would end there.
struct Receiver::Spectrum {
    explicit Spectrum(int frames) : framesPerSymbol(frames) {
        for (size_t d = 0; d < kDrifts.size(); ++d) {
            for (int f = 0; f < frames - 1; ++f) {
                for (int b = 0; b < kBins; ++b) {
                    const double angle = -2 * kPi * (kFirstBin + b) * kDrifts[d] * f;
                    rotations.push_back(static_cast<float>(std::cos(angle)));
                    rotations.push_back(static_cast<float>(std::sin(angle)));
                }
            }
        }
    }

    int framesPerSymbol;
    std::vector<float> rotations; // By drift, frame and bin.
    // Rings, in which each group adds up to 1. `shares` is best in noise, `apart` in long echo.
    std::vector<Bins> shares;
    std::vector<Bins> apart;
    std::vector<std::array<float, kGroups>> best; // The largest share in each group.
};

// What a burst sounded like: 16 values for each half byte, the shares of the 16 possible tones.
using Evidence = std::vector<float>;

// A burst that could not be read, if it ended at `at`.
struct Guess {
    Evidence evidence;
    float score;
    int64_t at;
};

struct Receiver::Memory {
    int size;
    std::vector<std::vector<Guess>> bursts;

    void add(std::vector<Guess> guesses) {
        if (bursts.size() == kKeptBursts) bursts.erase(bursts.begin());
        bursts.push_back(std::move(guesses));
    }

    void forgetOld(int64_t now) {
        bursts.erase(std::remove_if(bursts.begin(), bursts.end(),
            [&](const std::vector<Guess> & guesses) { return now - guesses.front().at > kKeepFrames; }), bursts.end());
    }

    // `evidence` together with every earlier burst that carried the same bytes.
    Evidence withCopies(const Evidence & evidence, bool & found) const {
        auto sum = evidence;
        found = false;
        for (const auto & guesses : bursts) {
            const Guess * copy = nullptr;
            float best = kAlike;
            for (const auto & guess : guesses) {
                float likeness = 0;
                for (size_t i = 0; i < evidence.size(); ++i) {
                    likeness += (evidence[i] - 1.0f / kTones) * (guess.evidence[i] - 1.0f / kTones);
                }
                // In noise each share spreads by about 1/16.
                likeness *= kTones * kTones / std::sqrt(static_cast<float>(evidence.size()));
                if (likeness > best) {
                    best = likeness;
                    copy = &guess;
                }
            }
            if (copy == nullptr) continue;
            found = true;
            for (size_t i = 0; i < sum.size(); ++i) sum[i] += copy->evidence[i];
        }
        return sum;
    }

    // Empty if it cannot be read. What is not `clear` counts only with the right checksum.
    std::vector<uint8_t> read(const Evidence & evidence, bool clear) const {
        const int parity = parityOf(size);
        const int total = size + parity;
        std::vector<uint8_t> code(total);
        std::vector<float> certainty(total);
        for (int i = 0; i < total; ++i) {
            certainty[i] = INFINITY;
            for (int half = 0; half < 2; ++half) {
                const float * tones = &evidence[(2 * i + half) * kTones];
                const auto top = std::max_element(tones, tones + kTones);
                float second = 0;
                for (const float * t = tones; t != tones + kTones; ++t) if (t != top) second = std::max(second, *t);
                code[i] |= static_cast<uint8_t>((top - tones) << (4 * half));
                certainty[i] = std::min(certainty[i], *top - second);
            }
        }
        std::vector<int> order(total);
        std::iota(order.begin(), order.end(), 0);
        std::sort(order.begin(), order.end(), [&](int a, int b) { return certainty[a] < certainty[b]; });

        const auto heard = code;
        for (int missing = 0; missing < parity; missing += 2) {
            if (!ReedSolomon::repair(code, parity, { order.begin(), order.begin() + missing })) continue;
            code.resize(size);
            // The more bytes are taken as missing, the easier any noise can be "repaired" into a message.
            if ((clear && missing == 0) || passesChecksum(code)) return code;
            code = heard;
        }
        return {};
    }
};

struct Receiver::Listener {
    struct Match {
        std::vector<uint8_t> bytes;
        float score;
        int64_t bestAt;
        int64_t seenAt;
        bool delivered;
    };
    BurstFormat format;
    size_t spectrum;
    size_t memory;
    int symbols;
    int halves; // Half bytes in a burst, parity included.
    std::vector<Match> matches;
    std::vector<Guess> guesses; // At the burst under way.
    int64_t noticedAt = 0;

    void guess(Evidence evidence, float score, int64_t now) {
        noticedAt = now;
        auto place = std::find_if(guesses.begin(), guesses.end(),
            [&](const Guess & it) { return now - it.at <= format.framesPerSymbol / 2; });
        if (place == guesses.end() && guesses.size() < kGuesses) {
            guesses.push_back({ std::move(evidence), score, now });
            return;
        }
        if (place == guesses.end()) {
            place = std::min_element(guesses.begin(), guesses.end(),
                [](const Guess & a, const Guess & b) { return a.score < b.score; });
        }
        if (score > place->score) *place = { std::move(evidence), score, now };
    }
};

Receiver::Receiver(const std::vector<BurstFormat> & formats, const std::vector<int> & sizes) {
    m_frames.resize(kLongestSymbol);
    int longest = 0;
    for (size_t i = 0; i < formats.size(); ++i) {
        Listener listener{};
        listener.format = formats[i];
        const int total = sizes[i] + parityOf(sizes[i]);
        listener.symbols = formats[i].symbols(total);
        listener.halves = 2 * total;
        longest = std::max(longest, listener.symbols * formats[i].framesPerSymbol);

        const auto spectrum = std::find_if(m_spectra.begin(), m_spectra.end(),
            [&](const Spectrum & s) { return s.framesPerSymbol == formats[i].framesPerSymbol; });
        listener.spectrum = static_cast<size_t>(spectrum - m_spectra.begin());
        if (spectrum == m_spectra.end()) m_spectra.emplace_back(formats[i].framesPerSymbol);

        const auto memory = std::find_if(m_memories.begin(), m_memories.end(),
            [&](const Memory & m) { return m.size == sizes[i]; });
        listener.memory = static_cast<size_t>(memory - m_memories.begin());
        if (memory == m_memories.end()) m_memories.push_back({ sizes[i], {} });
        m_listeners.push_back(std::move(listener));
    }
    for (auto & spectrum : m_spectra) {
        spectrum.shares.resize(longest);
        spectrum.apart.resize(longest);
        spectrum.best.resize(longest);
    }
    reset();
}

Receiver::~Receiver() = default;

void Receiver::reset() {
    m_filter = {};
    std::fill(m_frames.begin(), m_frames.end(), Frame{});
    for (auto & spectrum : m_spectra) {
        for (auto & shares : spectrum.shares) shares.fill(0);
        for (auto & apart : spectrum.apart) apart.fill(0);
        for (auto & best : spectrum.best) best.fill(0);
    }
    for (auto & listener : m_listeners) {
        listener.matches.clear();
        listener.guesses.clear();
    }
}

void Receiver::analyse(const float * frame) {
    // Two high-pass filters at 12 kHz. Loud voices and music would spill into the tones without them.
    static const double w = std::tan(kPi * 12000 / kSampleRateHz);
    std::array<float, kFrame> clean;
    std::copy_n(frame, kFrame, clean.begin());
    constexpr double q[2] = { 0.54119610, 1.30656296 }; // Butterworth
    for (int stage = 0; stage < 2; ++stage) {
        const double n = 1 / (1 + w / q[stage] + w * w);
        const double a1 = 2 * (w * w - 1) * n, a2 = (1 - w / q[stage] + w * w) * n;
        auto & z = m_filter[stage];
        for (auto & sample : clean) {
            const double x = std::isfinite(sample) ? std::clamp(sample, -1e6f, 1e6f) : 0;
            const double y = n * x + z[0];
            z[0] = -2 * n * x - a1 * y + z[1];
            z[1] = n * x - a2 * y;
            sample = static_cast<float>(y);
        }
    }

    auto & now = m_frames[m_now % kLongestSymbol];
    const auto & turn = turns();
    for (int b = 0; b < kBins; ++b) {
        float re = 0, im = 0;
        for (int i = 0, at = 0; i < kFrame; ++i, at = (at + kFirstBin + b) % kFrame) {
            re += clean[i] * turn[2 * at];
            im += clean[i] * turn[2 * at + 1];
        }
        now.re[b] = re;
        now.im[b] = im;
        now.shares[b] = re * re + im * im;
    }
    toShares(now.shares);

    for (auto & spectrum : m_spectra) {
        // The first frame of a symbol still holds the echo of the one before.
        const int frames = spectrum.framesPerSymbol - 1;
        const size_t slot = m_now % spectrum.shares.size();
        auto & apart = spectrum.apart[slot]; // Each frame by itself: weaker, but echoes and clicks spoil only some.
        apart.fill(0);
        for (int f = 0; f < frames; ++f) {
            const auto & past = m_frames[(m_now + kLongestSymbol - f) % kLongestSymbol];
            for (int b = 0; b < kBins; ++b) apart[b] += past.shares[b] / static_cast<float>(frames);
        }

        Bins together{}; // All frames, at the drift that makes the tones clearest.
        float clearest = -1;
        const float * rotation = spectrum.rotations.data();
        for (size_t d = 0; d < kDrifts.size(); ++d) {
            Bins re{}, im{}, shares;
            for (int f = 0; f < frames; ++f, rotation += 2 * kBins) {
                const auto & past = m_frames[(m_now + kLongestSymbol - f) % kLongestSymbol];
                for (int b = 0; b < kBins; ++b) {
                    re[b] += past.re[b] * rotation[2 * b] - past.im[b] * rotation[2 * b + 1];
                    im[b] += past.re[b] * rotation[2 * b + 1] + past.im[b] * rotation[2 * b];
                }
            }
            for (int b = 0; b < kBins; ++b) shares[b] = re[b] * re[b] + im[b] * im[b];
            toShares(shares);
            const auto best = bestShares(shares);
            const float sum = std::accumulate(best.begin(), best.end(), 0.0f);
            if (sum > clearest) {
                clearest = sum;
                together = shares;
            }
        }

        auto & shares = spectrum.shares[slot];
        for (int b = 0; b < kBins; ++b) shares[b] = (together[b] + apart[b]) / 2;
        spectrum.best[slot] = bestShares(shares);
    }
}

void Receiver::process(const float * frame, std::vector<Heard> & heard) {
    ++m_now;
    analyse(frame);

    for (size_t l = 0; l < m_listeners.size(); ++l) {
        auto & listener = m_listeners[l];
        const auto & spectrum = m_spectra[listener.spectrum];
        auto & memory = m_memories[listener.memory];
        const int perSymbol = listener.format.framesPerSymbol;
        const size_t ring = spectrum.shares.size();
        const auto slotOf = [&](int symbol) {
            return (m_now + ring - static_cast<size_t>((listener.symbols - 1 - symbol) * perSymbol)) % ring;
        };

        // How much would a burst that ends here stand out from noise?
        const int groups = listener.format.groups();
        float sum = 0;
        for (int half = 0; half < listener.halves; ++half) sum += spectrum.best[slotOf(half / groups)][half % groups];
        const auto noise = noiseOf(perSymbol);
        const float score =
            (sum / listener.halves - noise.mean) * std::sqrt(static_cast<float>(listener.halves)) / noise.deviation;

        if (score >= kNoticeable) {
            const auto evidenceIn = [&](const std::vector<Bins> & shares) {
                Evidence evidence;
                evidence.reserve(listener.halves * kTones);
                for (int half = 0; half < listener.halves; ++half) {
                    const float * tones = &shares[slotOf(half / groups)][half % groups * kTones];
                    evidence.insert(evidence.end(), tones, tones + kTones);
                }
                return evidence;
            };

            auto evidence = evidenceIn(spectrum.shares);
            auto bytes = memory.read(evidence, score >= kClear);
            if (bytes.empty()) bytes = memory.read(evidenceIn(spectrum.apart), false);
            if (bytes.empty()) {
                bool found;
                memory.forgetOld(m_now);
                const auto together = memory.withCopies(evidence, found);
                if (found) bytes = memory.read(together, false);
            }

            if (bytes.empty()) {
                if (listener.matches.empty()) listener.guess(std::move(evidence), score, m_now);
            } else {
                listener.guesses.clear();
                const auto known = std::find_if(listener.matches.begin(), listener.matches.end(),
                    [&](const Listener::Match & match) { return match.bytes == bytes; });
                if (known == listener.matches.end()) {
                    listener.matches.push_back({ std::move(bytes), score, m_now, m_now, false });
                } else {
                    known->seenAt = m_now;
                    if (score > known->score) {
                        known->score = score;
                        known->bestAt = m_now;
                    }
                }
            }
        }

        // Keep an unreadable burst once it is over.
        if (!listener.guesses.empty() && m_now - listener.noticedAt > perSymbol) {
            memory.add(std::move(listener.guesses));
            listener.guesses.clear();
        }

        // A burst can be read a few frames early and late. It is over when it was clearest.
        for (auto & match : listener.matches) {
            if (match.delivered || m_now - match.bestAt < kDeliveryDelay) continue;
            match.delivered = true;
            memory.bursts.clear();
            heard.push_back({ static_cast<int>(l), match.bytes });
        }
        listener.matches.erase(std::remove_if(listener.matches.begin(), listener.matches.end(),
            [&](const Listener::Match & match) { return match.delivered && m_now - match.seenAt > perSymbol; }),
            listener.matches.end());
    }
}

} // namespace noctule
