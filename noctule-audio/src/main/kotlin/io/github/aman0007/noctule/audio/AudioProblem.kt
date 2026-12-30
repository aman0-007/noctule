package io.github.aman0007.noctule.audio

import io.github.aman0007.noctule.core.session.FailureReason

/** Why audio cannot be used, in terms an app can act on. */
public sealed interface AudioProblem {
    /** `RECORD_AUDIO` is not granted. */
    public data object MicrophonePermissionMissing : AudioProblem

    /** Sound would go somewhere other than the loudspeaker. Ask the user to disconnect it. */
    public data class AudioRouteBlocked(val deviceType: OutputDeviceType) : AudioProblem

    /** Refused by the system: usually a phone call, or on Android 15+ an app in the background. */
    public data object AudioFocusDenied : AudioProblem

    /** Another app, such as an incoming call, took over during a burst. */
    public data object AudioFocusLost : AudioProblem

    /** Media volume is zero and could not be raised. */
    public data object SpeakerMuted : AudioProblem

    /** [AndroidPcmPort.stop] was called during a burst. */
    public data object PlaybackStopped : AudioProblem
    public data class MicrophoneUnavailable(val detail: String) : AudioProblem
    public data class SpeakerUnavailable(val detail: String) : AudioProblem

    /** One plain English sentence that tells the user what to do. Match on the type to translate it. */
    public val advice: String
        get() = when (this) {
            MicrophonePermissionMissing -> "Allow the microphone in the app settings."
            is AudioRouteBlocked -> "Disconnect your ${deviceType.plainName}. The sound must come from the phone's speaker."
            AudioFocusDenied, AudioFocusLost -> "A call or another app is using the sound. Finish it and try again."
            SpeakerMuted -> "Turn up the media volume and try again."
            PlaybackStopped -> "The sound was stopped. Try again."
            is MicrophoneUnavailable -> "A call or another app is using the microphone. Finish it and try again."
            is SpeakerUnavailable -> "The speaker did not start. Close other audio apps and try again."
        }
}

public class AudioProblemException(
    public val problem: AudioProblem,
    cause: Throwable? = null,
) : RuntimeException(problem.toString(), cause)

/** The specific problem behind a failed session, if it came from [AndroidPcmPort]. */
public val FailureReason.audioProblem: AudioProblem?
    get() = (this as? FailureReason.AudioUnavailable)?.cause?.audioProblem

/** The specific problem behind an exception, for example one thrown by `ResponderSession.listen`. */
public val Throwable.audioProblem: AudioProblem?
    get() = generateSequence(this) { it.cause }.take(8)
        .firstNotNullOfOrNull { (it as? AudioProblemException)?.problem }
