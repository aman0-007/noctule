# Sonic SDK

Offline proximity verification between Android phones over near-ultrasonic sound. Work in progress.
See also the [wire format](docs/WIRE_FORMAT.md).

| Module | Type | Status |
|---|---|---|
| `sonic-core` | Kotlin/JVM | Wire format, contracts and session state machines. |
| `sonic-modem-ggwave` | Android library + NDK | `ggwave` v0.4.3 behind `AcousticModem`. Not yet tried on real speakers. |
| `sonic-audio` | Android library, Kotlin only | Microphone, speaker, routing, volume and channel sensing. Not yet tried on real phones. |
| `sonic-auth` | Android library | HMAC tokens and ACKs, key derivation and rotation, redemption policies and the replay ledger. |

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
```

## Security: what the app must handle

This SDK makes proxy attendance and ticket sharing harder, not impossible.

- **Relays.** Sound can be relayed live over a phone call. Tokens expire within 60 seconds of being made
  (90 with the clocks a bucket apart), which stops recordings but not live relays.
- **Tickets that admit once need `RedemptionPolicy.SingleUse`.** The default, `MultiUse`, is for passes: every
  new token is admitted, including one from a copy of the ticket on another phone. With `SingleUse`, give each
  ticket its own `subjectId`, and do not reuse it: it stays spent until its issuer key ends, and 24 h longer.
- **Attendance broadcasts are symmetric.** A phone that can verify a room's broadcast can also forge it. Do not
  treat "verified on the student's phone" as proof. Have phones upload the token they heard, and verify it on
  your server along with when it arrived.
- **Offline gates do not know about each other.** Until they sync, each gate admits the same `SingleUse` ticket
  once, for as long as its key is valid. With `MultiUse`, a copied token works once per gate until it expires.
  To share redemptions, upload `ReplayStore.unsynced()`, and on the other gates pass each one to
  `redeem(redemption, RedemptionPolicy.MultiUse)`, then `markSynced`.
- **`keepUntilSynced`.** `RoomReplayStore` keeps every redemption until `markSynced` is called, so without it the
  database only grows. Pass `keepUntilSynced = false` if you do not sync.
- **Keys are yours to store.** The SDK never saves a key, and wipes its own copies from memory on `close()` as
  far as the JVM allows. Encrypt stored keys with a key from the Android Keystore, and exclude them from backups.
  Put issuer keys only on validators and your server: a stolen one can make any ticket in its scope. Scope them
  to a route and a day.
- **Validator clocks must be right.** A wrong clock refuses good tickets as expired, or accepts old ones.

## R8

Nothing to add: the libraries carry the rules they need. `sonic-modem-ggwave` keeps the class its native code
looks up by name, and Room, which `sonic-auth` uses, keeps its generated database. `sonic-core` and
`sonic-audio` use no reflection or JNI, so they need none.
