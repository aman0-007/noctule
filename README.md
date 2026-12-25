# Sonic SDK

Offline proximity verification between Android phones over near-ultrasonic sound. Work in progress.

| Module | Type | Status |
|---|---|---|
| `sonic-core` | Kotlin/JVM | Wire format, contracts and session state machines.  |
| `sonic-modem-ggwave` | Android library + NDK | `ggwave` v0.4.3 behind `AcousticModem`. Not yet tried on real speakers. |
| `sonic-audio` | Android library, Kotlin only | Microphone, speaker, routing, volume and channel sensing. Not yet tried on real phones. |
| `sonic-auth` | Android library | HMAC tokens and ACKs, key derivation and rotation, and the replay ledger. |
| `sonic-bench` | Android app | Two-phone smoke test. Has no security: its authenticator accepts everything. |

```
./gradlew :sonic-core:test    # needs a JDK only
./gradlew assembleDebug       # needs the Android SDK, platform 36, NDK 28.2 and CMake 3.22.1

# Real ggwave through the real JNI bridge, on the JVM. Also needs a host C++ compiler and cmake.
./gradlew :sonic-modem-ggwave:testDebugUnitTest
# The C++ layer under address, undefined-behaviour and thread sanitizers.
./gradlew :sonic-modem-ggwave:nativeTestMemory :sonic-modem-ggwave:nativeTestThread
# The same JVM test suite on a device or emulator.
./gradlew :sonic-modem-ggwave:connectedDebugAndroidTest

# Channel sensor against real ggwave bursts, plus routing, volume and playback logic, on the JVM.
./gradlew :sonic-audio:testDebugUnitTest
# Real AudioRecord and AudioTrack. Tests that capture are skipped unless RECORD_AUDIO is granted to
# dev.sonicsdk.audio.test, and the denied-permission test only runs without it.
./gradlew :sonic-audio:connectedDebugAndroidTest

# Authentication, including real sessions over a simulated channel. Then the Room ledger on a device.
./gradlew :sonic-auth:testDebugUnitTest
./gradlew :sonic-auth:connectedDebugAndroidTest

# Two-phone smoke test, minified. See docs/PHONE_TEST.md.
./gradlew :sonic-bench:assembleRelease
```

This makes proxy attendance and ticket sharing harder, not impossible: sound can be relayed live over a
phone call. See [the wire format](docs/WIRE_FORMAT.md).
