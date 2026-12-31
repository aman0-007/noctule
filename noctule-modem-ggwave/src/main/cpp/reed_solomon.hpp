#pragma once

#include <array>
#include <cstdint>
#include <vector>

namespace noctule {

// Repairs ggwave's Reed-Solomon codes. Unlike ggwave's own decoder it can also be told which bytes are
// missing, and it never fails on hostile input.
//
// Bytes are elements of GF(256) with polynomial 0x11D. A codeword is a polynomial, highest power first,
// that is zero at 2^0 ... 2^(parity-1).
class ReedSolomon {
public:
    // Repairs `code`, whose last `parity` bytes are parity, if at most (parity - missing.size()) / 2 bytes
    // are wrong besides the missing ones. Returns false, with `code` unchanged, if it cannot.
    static bool repair(std::vector<uint8_t> & code, int parity, const std::vector<int> & missing) {
        const auto & gf = Field::get();
        const int n = static_cast<int>(code.size());
        const int gone = static_cast<int>(missing.size());
        if (gone > parity || n > 255) return false;

        const auto syndromes = check(code, parity);
        if (isZero(syndromes)) return true;

        // Berlekamp-Massey, starting from the positions that are known to be missing. Lowest power first.
        std::vector<uint8_t> locator(parity + 1, 0), previous, next;
        locator[0] = 1;
        for (int i = 0; i < gone; ++i) {
            const uint8_t root = gf.pow(n - 1 - missing[i]);
            for (int j = i + 1; j > 0; --j) locator[j] ^= gf.mul(locator[j - 1], root);
        }
        previous = locator;
        int length = gone;
        for (int r = gone; r < parity; ++r) {
            uint8_t gap = 0;
            for (int i = 0; i <= r; ++i) gap ^= gf.mul(locator[i], syndromes[r - i]);
            previous.insert(previous.begin(), 0);
            previous.pop_back();
            if (gap == 0) continue;
            next = locator;
            for (int i = 0; i <= parity; ++i) next[i] ^= gf.mul(gap, previous[i]);
            if (2 * length <= r + gone) {
                length = r + gone + 1 - length;
                for (int i = 0; i <= parity; ++i) previous[i] = gf.div(locator[i], gap);
            }
            locator = next;
        }
        int degree = parity;
        while (degree > 0 && locator[degree] == 0) --degree;
        if (degree == 0 || degree != length) return false;

        // The errors are where the locator is zero. Forney's formula gives their values.
        std::vector<uint8_t> evaluator(parity, 0);
        for (int i = 0; i < parity; ++i) {
            for (int j = 0; j <= i; ++j) evaluator[i] ^= gf.mul(syndromes[i - j], locator[j]);
        }
        auto repaired = code;
        int found = 0;
        for (int at = 0; at < n; ++at) {
            const int power = n - 1 - at;
            const uint8_t inverse = gf.pow(255 - power);
            if (value(locator, inverse) != 0) continue;
            ++found;
            uint8_t slope = 0;
            for (int i = 1; i <= degree; i += 2) slope ^= gf.mul(locator[i], gf.pow((255 - power) * (i - 1)));
            if (slope == 0) return false;
            repaired[at] ^= gf.mul(gf.pow(power), gf.div(value(evaluator, inverse), slope));
        }
        if (found != degree || !isZero(check(repaired, parity))) return false;
        code = std::move(repaired);
        return true;
    }

private:
    struct Field {
        std::array<uint8_t, 255> exp{};
        std::array<uint8_t, 256> log{};

        Field() {
            int x = 1;
            for (int i = 0; i < 255; ++i) {
                exp[i] = static_cast<uint8_t>(x);
                log[x] = static_cast<uint8_t>(i);
                x = (x << 1) ^ (x & 0x80 ? 0x11D : 0);
            }
        }
        static const Field & get() {
            static const Field field;
            return field;
        }
        uint8_t pow(int power) const { return exp[power % 255]; }
        uint8_t mul(uint8_t a, uint8_t b) const { return a == 0 || b == 0 ? 0 : exp[(log[a] + log[b]) % 255]; }
        // `b` must not be 0.
        uint8_t div(uint8_t a, uint8_t b) const { return a == 0 ? 0 : exp[(log[a] + 255 - log[b]) % 255]; }
    };

    static std::vector<uint8_t> check(const std::vector<uint8_t> & code, int parity) {
        const auto & gf = Field::get();
        std::vector<uint8_t> syndromes(parity, 0);
        for (int i = 0; i < parity; ++i) {
            for (const auto byte : code) syndromes[i] = gf.mul(syndromes[i], gf.pow(i)) ^ byte;
        }
        return syndromes;
    }

    static bool isZero(const std::vector<uint8_t> & bytes) {
        for (const auto byte : bytes) if (byte != 0) return false;
        return true;
    }

    // Of a polynomial with its lowest power first.
    static uint8_t value(const std::vector<uint8_t> & polynomial, uint8_t x) {
        uint8_t sum = 0;
        for (auto it = polynomial.rbegin(); it != polynomial.rend(); ++it) sum = Field::get().mul(sum, x) ^ *it;
        return sum;
    }
};

} // namespace noctule
