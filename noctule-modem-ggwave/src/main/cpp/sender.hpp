#pragma once

#include "burst_format.hpp"

#include <cstdint>
#include <vector>

namespace noctule {

// The payload followed by its parity.
std::vector<uint8_t> withParity(const uint8_t * bytes, int size);

// The burst for `code`, as loud as fits into -1..1.
std::vector<float> synthesise(const BurstFormat & format, const std::vector<uint8_t> & code);

} // namespace noctule
