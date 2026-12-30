        // Added by Noctule. ggwave lets each frame vote for its loudest bin and drops a tone without a
        // majority. Here every frame adds the share of energy each bin has within its 16-bin group, so
        // weak evidence adds up over the symbol, and one frame spoiled by a click counts no more than
        // any other.
        constexpr float kToneShare = 0.2f; // A clear tone scores near 1, pure noise about 0.15.
        for (int k = 0; k < totalTxs; k += protocol.extra) {
            for (int j = 0; j < protocol.bytesPerTx; ++j) {
                const int byteIndex = (k/protocol.extra)*protocol.bytesPerTx + j;
                if (byteIndex >= totalLength) break;

                for (int nibble = 0; nibble < 2; ++nibble) {
                    // Narrow protocols send the two halves of a byte one after the other.
                    const int symbol = protocol.extra == 1 ? k : k + nibble;
                    const int firstBin = binStart + 2*j*binDelta + nibble*binOffset;

                    float evidence[16] = {};
                    for (int i = 0; i < protocol.framesPerTx; ++i) {
                        const int historyId = (historyStartId + symbol*protocol.framesPerTx + i) % (int) m_rx.spectrumHistoryFixed.size();
                        const auto * bins = &m_rx.spectrumHistoryFixed[historyId][firstBin];
                        float total = 0.0f;
                        for (int b = 0; b < 16; ++b) total += bins[b];
                        if (total == 0.0f) continue;
                        for (int b = 0; b < 16; ++b) evidence[b] += bins[b]/total;
                    }

                    int best = 0;
                    for (int b = 1; b < 16; ++b) {
                        if (evidence[b] > evidence[best]) best = b;
                    }
                    m_rx.detectedBins[2*byteIndex + nibble] = best;
                    ++txNeededTotal;
                    if (evidence[best] >= kToneShare*protocol.framesPerTx) ++txDetectedTotal;
                }
            }
        }
