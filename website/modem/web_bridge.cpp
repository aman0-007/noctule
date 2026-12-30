#include "modem.hpp"

#include <emscripten/emscripten.h>

#include <vector>

// The browser's counterpart of jni_bridge.cpp. JavaScript copies data in and out of these buffers.
namespace {
std::vector<float> g_pcm;
std::vector<uint8_t> g_records;
} // namespace

extern "C" {

// Returns the number of samples, which start at pcm().
EMSCRIPTEN_KEEPALIVE int encode(int profile, const uint8_t * bytes, int size) {
    g_pcm = noctule::encode(static_cast<noctule::Profile>(profile), bytes, size);
    return static_cast<int>(g_pcm.size());
}
EMSCRIPTEN_KEEPALIVE float * pcm() { return g_pcm.data(); }

// Listens to every frame size at the default and the slower speed, like the SDK does.
EMSCRIPTEN_KEEPALIVE noctule::Decoder * openDecoder() {
    return new noctule::Decoder({ noctule::Profile::Balanced, noctule::Profile::Robust }, { 12, 24, 44 });
}
EMSCRIPTEN_KEEPALIVE void closeDecoder(noctule::Decoder * decoder) { delete decoder; }

// Returns the size of the records at records(): profile(1) size(1) payload(size).
EMSCRIPTEN_KEEPALIVE int decode(noctule::Decoder * decoder, const float * samples, int count) {
    std::vector<noctule::Payload> payloads;
    decoder->decode(samples, static_cast<size_t>(count), payloads);
    g_records.clear();
    for (const auto & payload : payloads) {
        g_records.push_back(static_cast<uint8_t>(payload.profile));
        g_records.push_back(static_cast<uint8_t>(payload.bytes.size()));
        g_records.insert(g_records.end(), payload.bytes.begin(), payload.bytes.end());
    }
    return static_cast<int>(g_records.size());
}
EMSCRIPTEN_KEEPALIVE uint8_t * records() { return g_records.data(); }

}
