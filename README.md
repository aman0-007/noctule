<p align="center">
  <img src="docs/brand/icon.svg" alt="Sonic SDK icon: a wax seal with a bat on it" width="112">
</p>

<h1 align="center">Sonic SDK</h1>

<p align="center">
  <img src="docs/brand/banner.png" alt="Eep, an orange bat, sends musical notes to Eeko, a teal bat with big ears" width="100%">
</p>

<p align="center"><strong>Eep</strong> talks, <strong>Eeko</strong> listens. <a href="sonic-eeko/README.md">Watch them pass a message between two phones.</a></p>

Offline proximity verification between Android phones over near-ultrasonic sound. Work in progress: a first
test between two real phones worked, but range, noise and different phone models have not been measured.
See also the [wire format](docs/WIRE_FORMAT.md).

| Module | Type | Status |
|---|---|---|
| `sonic-core` | Kotlin/JVM | Wire format, contracts and session state machines. |
| `sonic-modem-ggwave` | Android library + NDK | `ggwave` v0.4.3 behind `AcousticModem`. |
| `sonic-audio` | Android library, Kotlin only | Microphone, speaker, routing, volume and channel sensing. |
| `sonic-auth` | Android library | HMAC tokens and ACKs, key derivation and rotation, redemption policies and the replay ledger. |
| `sonic-android` | Android library (optional) | High-level `SonicClient` wrapper wiring all four modules into a simple API. |
| `sonic-demo` | Android app | Small Kotlin test APK (`dev.sonicsdk.demo`) for testing between two phones. |
| `sonic-eeko` | Android app | [Eeko](sonic-eeko/README.md): type a text, and two cartoon bats show every step of its trip by sound. |

## Using in your Android app

> **v0.1.0 has a playback bug:** it never uses its preferred playback mode, and `RoutePolicy.ForceSpeaker` can stall.
> Until the next release, use commit `46bd2205dc` in place of `v0.1.0`.

### Via JitPack (recommended — no token required)

Add JitPack in `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}
```

#### Option 1: All-in-one (simplest)

```kotlin
dependencies {
    implementation("com.github.aman0-007.sonic-sdk:sonic-android:v0.1.0")
}
```

```kotlin
val sonic = SonicClient(context) // call sonic.close() when done

// Sender phone (request RECORD_AUDIO first)
val result = sonic.sendToken(tokenKey)

// Validator phone
sonic.listen(keys = issuerKeyRing, domainId = 0x1234).collect { event ->
    // ResponderEvent.Accepted / Rejected / ...
}
```

#### Option 2: Pick only the module you need

`sonic-audio`, `sonic-auth`, and `sonic-modem-ggwave` do not depend on each other — each depends only on `sonic-core`:

```kotlin
dependencies {
    implementation("com.github.aman0-007.sonic-sdk:sonic-core:v0.1.0")         // JVM or Android, standalone
    implementation("com.github.aman0-007.sonic-sdk:sonic-modem-ggwave:v0.1.0") // modem + sonic-core only
    implementation("com.github.aman0-007.sonic-sdk:sonic-audio:v0.1.0")        // audio + sonic-core only
    implementation("com.github.aman0-007.sonic-sdk:sonic-auth:v0.1.0")         // auth + replay DB + sonic-core only
}
```

### Via GitHub Packages (requires a GitHub token with `read:packages`)

All 5 library modules are also published as `dev.sonicsdk:<module>:<version>` when a `v*` tag is pushed via `.github/workflows/publish.yml`:

```kotlin
maven {
    url = uri("https://maven.pkg.github.com/aman0-007/sonic-sdk")
    credentials {
        username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_ACTOR")
        password = providers.gradleProperty("gpr.key").orNull ?: System.getenv("GITHUB_TOKEN")
    }
}
```

### Publishing a release on JitPack

1. Push a version tag (or create a GitHub Release):
   ```bash
   git tag v0.1.0
   git push origin v0.1.0
   ```
   *(This also triggers `.github/workflows/publish.yml` to publish to GitHub Packages.)*
2. Open https://jitpack.io, enter `aman0-007/sonic-sdk`, click **Look up**, and click **Get it** next to the tag.
3. Build configuration lives in `jitpack.yml` (OpenJDK 21, Android SDK 36, NDK `28.2.13676358`, CMake `3.22.1`; excludes the two apps).
4. Optional: add a GitHub webhook to `https://jitpack.io/api/webhooks` (`application/json`) to build snapshots on push.

To test publishing locally from this repo:

```bash
./gradlew publishToMavenLocal
```

## Building and testing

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
