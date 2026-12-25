# Provides GGWAVE_SOURCE_DIR with the pinned ggwave v0.4.3 sources.
#
# Only the six files we compile are fetched, each checked against its SHA-256: the full repository is
# 19 MB of media and examples. For offline builds, pass -DGGWAVE_SOURCE_DIR=<ggwave checkout>.

set(GGWAVE_COMMIT a38e38b7373f9adf45baf737a104206664b225a1) # tag ggwave-v0.4.3

if(NOT GGWAVE_SOURCE_DIR)
    set(GGWAVE_SOURCE_DIR "${CMAKE_CURRENT_LIST_DIR}/../../../.cxx/ggwave-${GGWAVE_COMMIT}")
    get_filename_component(GGWAVE_SOURCE_DIR "${GGWAVE_SOURCE_DIR}" ABSOLUTE)
    # ABIs are configured in parallel and share this directory.
    file(LOCK "${GGWAVE_SOURCE_DIR}" DIRECTORY GUARD FILE)
    set(_files
        "include/ggwave/ggwave.h=ed03a28e7299a2d686bf28d747b177a1ead059e0563e11807ee6e96fa9e3dda0"
        "src/ggwave.cpp=97404255fe603511e7123efa1bf41b25fd7bdc80e837ac4742a3170fab287a0f"
        "src/fft.h=1ec89c52f15a9bb25badbb6dde4612d5aedb445d946a7f571c4363523903de55"
        "src/reed-solomon/gf.hpp=4b0f806c4bda5dfee0a01343b664e83d2064a198c1c7cc69b3ae36d8dfba3055"
        "src/reed-solomon/poly.hpp=9c8fa3b3099144009002a8543a11d756e26d633ac005f1e07ce0e5eff900f020"
        "src/reed-solomon/rs.hpp=b1e42030ed26981c2074152a839d2fa3006af97925f687052e8497e02497c2b7")
    foreach(_entry IN LISTS _files)
        string(REPLACE "=" ";" _entry "${_entry}")
        list(GET _entry 0 _path)
        list(GET _entry 1 _hash)
        # Skips the download if the file is already there with the right hash.
        file(DOWNLOAD
            "https://raw.githubusercontent.com/ggerganov/ggwave/${GGWAVE_COMMIT}/${_path}"
            "${GGWAVE_SOURCE_DIR}/${_path}"
            EXPECTED_HASH SHA256=${_hash}
            TLS_VERIFY ON)
    endforeach()
    file(LOCK "${GGWAVE_SOURCE_DIR}" DIRECTORY RELEASE)
endif()
