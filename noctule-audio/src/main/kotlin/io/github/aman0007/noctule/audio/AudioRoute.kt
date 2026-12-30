package io.github.aman0007.noctule.audio

import android.media.AudioDeviceInfo

public enum class OutputDeviceType(internal val isHeadset: Boolean) {
    BUILTIN_SPEAKER(false),
    WIRED_HEADPHONES(true),
    WIRED_HEADSET(true),
    USB_HEADSET(true),
    BLUETOOTH_A2DP(true),
    BLUETOOTH_SCO(true),
    BLE_AUDIO(true),
    HEARING_AID(true),

    /** Anything else, such as HDMI or a car. Only blocks if sound is really routed there. */
    OTHER(false),
    ;

    internal val plainName: String
        get() = when (this) {
            WIRED_HEADPHONES, WIRED_HEADSET, USB_HEADSET -> "headphones"
            BLUETOOTH_A2DP, BLUETOOTH_SCO, BLE_AUDIO -> "Bluetooth audio"
            HEARING_AID -> "hearing aid audio"
            BUILTIN_SPEAKER, OTHER -> "external speaker"
        }

    internal companion object {
        fun of(androidType: Int): OutputDeviceType = when (androidType) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> BUILTIN_SPEAKER
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> WIRED_HEADPHONES
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> WIRED_HEADSET
            // USB-C earphone adapters often report plain TYPE_USB_DEVICE.
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> USB_HEADSET
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> BLUETOOTH_A2DP
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> BLUETOOTH_SCO
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST -> BLE_AUDIO
            AudioDeviceInfo.TYPE_HEARING_AID -> HEARING_AID
            else -> OTHER
        }
    }
}

public enum class RoutePolicy {
    /** Fail with [AudioProblem.AudioRouteBlocked] while a headset is in use. */
    BlockOnHeadset,

    /**
     * Ask for the loudspeaker even if a headset is connected. Best effort: a burst still fails with
     * [AudioProblem.AudioRouteBlocked] if the system routes it elsewhere. Volume is not raised while
     * a headset is connected, because Android would raise the headset's volume instead.
     */
    ForceSpeaker,
}

internal object RouteGuard {
    /** Before playing: is anything connected that this policy refuses? */
    fun beforePlayback(policy: RoutePolicy, outputs: List<OutputDeviceType>): AudioProblem? = when (policy) {
        RoutePolicy.BlockOnHeadset -> headsetIn(outputs)?.let { AudioProblem.AudioRouteBlocked(it) }
        RoutePolicy.ForceSpeaker -> null
    }

    /**
     * While playing: also checks where the system is really sending this burst, which is null until
     * it has decided.
     */
    fun duringPlayback(
        policy: RoutePolicy,
        outputs: List<OutputDeviceType>,
        routedTo: OutputDeviceType?,
    ): AudioProblem? = beforePlayback(policy, outputs)
        ?: routedTo?.takeIf { it != OutputDeviceType.BUILTIN_SPEAKER }?.let { AudioProblem.AudioRouteBlocked(it) }

    fun headsetIn(outputs: List<OutputDeviceType>): OutputDeviceType? = outputs.firstOrNull { it.isHeadset }
}
