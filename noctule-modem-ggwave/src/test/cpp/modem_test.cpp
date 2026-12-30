// Exercises the C++ layer under sanitizers. Behaviour is covered by the shared Kotlin tests.
#include "modem.hpp"

#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <random>
#include <stdexcept>
#include <thread>

using noctule::Decoder;
using noctule::Payload;
using noctule::Profile;

namespace {

constexpr Profile kProfiles[] = { Profile::Robust, Profile::Balanced, Profile::Fast, Profile::Narrowband };

void check(bool ok, const char * what) {
    if (!ok) {
        std::fprintf(stderr, "FAILED: %s\n", what);
        std::exit(1);
    }
}

std::vector<uint8_t> randomBytes(int size, unsigned seed) {
    std::mt19937 rng(seed);
    std::vector<uint8_t> out(size);
    for (auto & b : out) b = static_cast<uint8_t>(rng());
    return out;
}

void roundTrip(Profile profile, int size, unsigned seed) {
    const auto payload = randomBytes(size, seed);
    auto pcm = noctule::encode(profile, payload.data(), size);
    pcm.resize(pcm.size() + noctule::kSampleRateHz / 4);
    Decoder decoder({ profile }, { size });
    std::vector<Payload> out;
    // An awkward chunk size, so frames straddle calls.
    for (size_t i = 0; i < pcm.size(); i += 777) decoder.decode(&pcm[i], std::min<size_t>(777, pcm.size() - i), out);
    const auto matches = std::count_if(out.begin(), out.end(), [&](const Payload & p) { return p.bytes == payload; });
    check(matches == 1, "payload decoded exactly once");
}

void roundTrips() {
    for (const auto profile : kProfiles) for (const int size : { 12, 24, 44 }) roundTrip(profile, size, size);
}

void openCloseStress() {
    for (int i = 0; i < 300; ++i) {
        Decoder decoder({ kProfiles[i % 4], kProfiles[(i + 1) % 4] }, { 12, 24 });
        std::vector<float> partial(1500, 0.1f);
        std::vector<Payload> out;
        decoder.decode(partial.data(), partial.size(), out);
        decoder.reset();
    }
    check(Decoder::liveCount() == 0, "all decoders destroyed");
}

// Random and extreme input must not trip ggwave's assertions, which would abort an app.
void hostileInput() {
    std::mt19937 rng(1);
    std::normal_distribution<float> noise(0, 1);
    Decoder decoder({ std::begin(kProfiles), std::end(kProfiles) }, { 12, 24 });
    std::vector<Payload> out;
    std::vector<float> frame(1024);
    for (const float level : { 0.0f, 1e-20f, 0.05f, 1.0f, 1e6f }) {
        for (int i = 0; i < 400; ++i) {
            for (auto & s : frame) s = noise(rng) * level;
            decoder.decode(frame.data(), frame.size(), out);
        }
    }
}

void concurrentUse() {
    std::vector<std::thread> threads;
    for (int t = 0; t < 4; ++t) {
        threads.emplace_back([t] {
            for (int i = 0; i < 6; ++i) roundTrip(kProfiles[(t + i) % 4], i % 2 ? 12 : 24, t * 100 + i);
        });
    }
    for (auto & thread : threads) thread.join();
}

void badArguments() {
    const uint8_t byte = 0;
    for (const int size : { 0, -1, 65 }) {
        try {
            noctule::encode(Profile::Fast, &byte, size);
            check(false, "bad size must throw");
        } catch (const std::invalid_argument &) {}
    }
    try {
        Decoder decoder({ Profile::Fast, static_cast<Profile>(9) }, { 12 });
        check(false, "bad profile must throw");
    } catch (const std::invalid_argument &) {}
    try {
        Decoder decoder({}, { 12 });
        check(false, "empty profiles must throw");
    } catch (const std::invalid_argument &) {}
    try {
        Decoder decoder({ Profile::Fast }, {});
        check(false, "empty payloadSizes must throw");
    } catch (const std::invalid_argument &) {}
    {
        const auto payload = randomBytes(12, 99);
        auto pcm = noctule::encode(Profile::Fast, payload.data(), 12);
        pcm.resize(pcm.size() + noctule::kSampleRateHz / 4);
        Decoder decoder({ Profile::Fast, Profile::Fast }, { 12, 12 });
        std::vector<Payload> out;
        decoder.decode(pcm.data(), pcm.size(), out);
        const auto matches = std::count_if(out.begin(), out.end(), [&](const Payload & p) { return p.bytes == payload; });
        check(matches == 1, "duplicate config emitted payload once");
    }
    check(Decoder::liveCount() == 0, "failed construction is not counted");
}

} // namespace

int main() {
    roundTrips();
    openCloseStress();
    hostileInput();
    concurrentUse();
    badArguments();
    std::puts("modem_test: all passed");
}
