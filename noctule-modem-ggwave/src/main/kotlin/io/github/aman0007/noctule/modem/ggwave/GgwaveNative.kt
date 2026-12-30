package io.github.aman0007.noctule.modem.ggwave

import io.github.aman0007.noctule.core.modem.ModemProfile

/**
 * Raw JNI surface. Names and signatures are registered by hand in `jni_bridge.cpp` and kept by
 * `consumer-rules.pro`. Handles are not validated here: [GgwaveDecoder] guarantees they are live.
 */
internal object GgwaveNative {
    init {
        System.loadLibrary("noctule_modem_ggwave")
    }

    /** Does nothing itself, but forces the library to load. */
    fun load() = Unit

    external fun encode(profile: Int, payload: ByteArray): FloatArray
    external fun openDecoder(profiles: IntArray, payloadSizes: IntArray): Long
    external fun decode(handle: Long, pcm: FloatArray, length: Int): ByteArray?
    external fun resetDecoder(handle: Long)
    external fun closeDecoder(handle: Long)

    /** Decoders alive in native memory, for leak tests. */
    external fun liveDecoders(): Int
}

/** Matches `noctule::Profile`. Spelled out so reordering the public enum cannot break the bridge. */
internal val ModemProfile.nativeId: Int
    get() = when (this) {
        ModemProfile.ROBUST -> 0
        ModemProfile.BALANCED -> 1
        ModemProfile.FAST -> 2
        ModemProfile.NARROWBAND -> 3
    }
