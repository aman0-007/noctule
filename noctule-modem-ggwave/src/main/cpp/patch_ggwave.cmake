# Copies pinned ggwave.cpp into the build directory and applies four targeted fixes without
# modifying the SHA-256-verified cached source download: two for safety and memory, two for noise.

# Replaces everything from `begin` up to, but not including, `end`.
function(_noctule_replace_block source_var name begin end replacement)
    set(_src "${${source_var}}")
    string(FIND "${_src}" "${begin}" _begin_pos)
    if(_begin_pos EQUAL -1)
        message(FATAL_ERROR "Failed to apply ggwave ${name} patch: start not found")
    endif()
    string(SUBSTRING "${_src}" 0 ${_begin_pos} _head)
    string(SUBSTRING "${_src}" ${_begin_pos} -1 _rest)
    string(FIND "${_rest}" "${end}" _end_pos)
    if(_end_pos EQUAL -1)
        message(FATAL_ERROR "Failed to apply ggwave ${name} patch: end not found")
    endif()
    string(SUBSTRING "${_rest}" ${_end_pos} -1 _tail)
    set(${source_var} "${_head}${replacement}${_tail}" PARENT_SCOPE)
endfunction()

function(noctule_patch_ggwave source_dir out_cpp)
    file(READ "${source_dir}/src/ggwave.cpp" _ggwave_src)

    # 1. Check calloc() return value so OOM returns false instead of leaving null pointers (SIGSEGV).
    set(_oom_find "    m_heap = calloc(m_heapSize, 1);\n\n    m_heapSize = 0;")
    set(_oom_repl "    m_heap = calloc(m_heapSize, 1);\n    if (m_heap == nullptr) {\n        ggprintf(\"Error: out of memory allocating %d bytes\\n\", heapSize0);\n        return false;\n    }\n\n    m_heapSize = 0;")
    string(FIND "${_ggwave_src}" "${_oom_find}" _oom_pos)
    if(_oom_pos EQUAL -1)
        message(FATAL_ERROR "Failed to apply ggwave OOM patch: pattern not found")
    endif()
    string(REPLACE "${_oom_find}" "${_oom_repl}" _ggwave_src "${_ggwave_src}")

    # 2. Size fixed-length TX waveform buffers for the burst rather than kMaxRecordedFrames (12 MiB).
    set(_tx_find "            ::ggalloc(m_tx.outputTmp,       kMaxRecordedFrames*m_samplesPerFrame*m_sampleSizeOut, p, n);\n            ::ggalloc(m_tx.outputI16,       kMaxRecordedFrames*m_samplesPerFrame, p, n);")
    set(_tx_repl "            const int maxTxFrames = (m_isFixedPayloadLength && !m_needResampling)\n                ? GG_MIN(kMaxRecordedFrames, 2*m_nMarkerFrames + 2*totalTxs*maxFramesPerTx(Protocols::tx(), false) + 16)\n                : kMaxRecordedFrames;\n            ::ggalloc(m_tx.outputTmp,       maxTxFrames*m_samplesPerFrame*m_sampleSizeOut, p, n);\n            ::ggalloc(m_tx.outputI16,       maxTxFrames*m_samplesPerFrame, p, n);")
    string(FIND "${_ggwave_src}" "${_tx_find}" _tx_pos)
    if(_tx_pos EQUAL -1)
        message(FATAL_ERROR "Failed to apply ggwave TX buffer sizing patch: pattern not found")
    endif()
    string(REPLACE "${_tx_find}" "${_tx_repl}" _ggwave_src "${_ggwave_src}")

    # 3. Scale each group of 16 tone bins on its own. Scaled together, one loud sound anywhere above
    # 15 kHz rounds the quieter tones of a message down to zero.
    set(_scale_begin "    // float -> uint8_t\n    amax = 255.0f/(amax == 0.0f ? 1.0f : amax);")
    set(_scale_end "    // float -> uint16_t")
    set(_scale_repl [[
    // Added by Noctule: one scale per group of 16 bins.
    for (int first = m_rx.minFreqStart; first + 16 <= m_samplesPerFrame/2; first += 16) {
        float groupMax = 0.0f;
        for (int i = first; i < first + 16; ++i) groupMax = GG_MAX(groupMax, m_rx.spectrum[i]);
        const float scale = 255.0f/(groupMax == 0.0f ? 1.0f : groupMax);
        for (int i = first; i < first + 16; ++i) {
            m_rx.spectrumHistoryFixed[m_rx.historyIdFixed][i] = GG_MIN(255.0f, (float) round(m_rx.spectrum[i]*scale));
        }
    }

]])
    _noctule_replace_block(_ggwave_src "group scale" "${_scale_begin}" "${_scale_end}" "${_scale_repl}")

    # 4. Add up the evidence for each tone over a symbol instead of taking a majority vote.
    file(READ "${CMAKE_CURRENT_FUNCTION_LIST_DIR}/soft_decision.inc" _soft_repl)
    _noctule_replace_block(_ggwave_src "soft decision"
        "        for (int k = 0; k < totalTxs; ++k) {\n            if (k % protocol.extra == 0) {\n                m_rx.detectedTones.zero(16*nTones);"
        "        if (txDetectedTotal < 0.75*txNeededTotal) {"
        "${_soft_repl}\n")

    get_filename_component(_out_dir "${out_cpp}" DIRECTORY)
    file(MAKE_DIRECTORY "${_out_dir}")
    file(WRITE "${out_cpp}" "${_ggwave_src}")
endfunction()
