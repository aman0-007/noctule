# Copies pinned ggwave.cpp into the build directory and applies two targeted safety/memory fixes
# without modifying the SHA-256-verified cached source download.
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

    get_filename_component(_out_dir "${out_cpp}" DIRECTORY)
    file(MAKE_DIRECTORY "${_out_dir}")
    file(WRITE "${out_cpp}" "${_ggwave_src}")
endfunction()
