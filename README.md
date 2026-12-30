<p align="center">
  <img src="docs/brand/logo-red-animated.svg" alt="Noctule logo in red: a bat on a wax seal, its wavy edge turning" width="120">
  <img src="docs/brand/logo-blue-animated.svg" alt="Noctule logo in blue" width="120">
</p>

<h1 align="center">Noctule</h1>

<p align="center">
  <img src="docs/brand/banner.png" alt="Eep, an orange bat, sends musical notes to Eeko, a teal bat with big ears" width="100%">
</p>

<p align="center">
  <img src="docs/brand/eep.svg" alt="Eep, the orange bat who talks" width="180">
  <img src="docs/brand/eeko.svg" alt="Eeko, the teal bat who listens" width="180">
</p>

<p align="center"><strong>Eep</strong> talks, <strong>Eeko</strong> listens. <a href="noctule-eeko/README.md">Watch them pass a message between two phones.</a></p>

Named after the [noctule](https://en.wikipedia.org/wiki/Common_noctule), a bat whose calls are near the top of
human hearing, like the sound this SDK uses. All logos and bats are in [docs/brand](docs/brand).

Offline proximity verification between Android phones over near-ultrasonic sound. Work in progress: a first
test between two real phones worked, but range, noise and different phone models have not been measured.
See also the [wire format](docs/WIRE_FORMAT.md).

**Not using Kotlin?** There are packages for [Flutter](flutter/README.md) and
[React Native](react-native/README.md), on Android phones. All three understand each other.

## Quick start

Android 8 (API 26) or newer, on both phones.

**1. Add JitPack and the SDK**

```kotlin
// settings.gradle.kts, inside dependencyResolutionManagement { repositories { ... } }
maven { url = uri("https://jitpack.io") }

// app/build.gradle.kts
implementation("com.github.aman0-007.noctule:noctule-android:d8b3b0e372")
```

**2. Ask for the microphone** (the SDK's manifest already declares `RECORD_AUDIO`)

```kotlin
val askForMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> /* start */ }
askForMic.launch(Manifest.permission.RECORD_AUDIO)
```

**3. Talk and listen**

```kotlin
val noctule = NoctuleClient(context) // noctule.close() when done, for example in onDestroy

// Hear texts from nearby phones
lifecycleScope.launch {
    noctule.messages()
        .catch { problem -> show(problem.audioProblem?.advice ?: "Listening stopped") } // no permission, headphones...
        .collect { text -> show(text) }
}

// Send one
lifecycleScope.launch {
    when (noctule.send("Hello", onProgress = { if (it.attempt > 1) show("Trying again (${it.attempt})") })) {
        SendResult.Delivered -> show("Someone heard it")
        SendResult.NoReply -> show("Nobody replied")
        SendResult.ChannelBusy -> show("Too noisy, try again")
        else -> show("Check the microphone and speaker")
    }
}
```

Everything here is safe on the main thread, and callbacks arrive where you called from, so they may touch the screen.
`close()` turns the microphone off and ends whatever is still running.

A phone can do both at once. A text holds up to 280 bytes: 280 plain English letters, or about 90 Hindi ones.
Texts over 36 bytes are sent in parts, which takes about 4 seconds for each 35 bytes.
To reach many phones at once, use `send(text, waitForReply = false)`.

`send` repeats the message until a phone replies or 20 seconds are over. Change that with
`send(text, tryFor = 60.seconds)`. It starts at half volume, gets louder with each try, and mixes in a slower,
sturdier mode from the third try. Tickets repeat in the same way. A half-heard message is never shown: the next repeat delivers it whole, once.

Only one phone can talk at a time. In simulations of short texts sent to one listener at the same moment:

| Phones sending together | Arrived within 20 s | Arrived within 60 s |
|---|---|---|
| 2 | 2 | 2 |
| 5 | 4.3 | 5 |
| 10 | 3.1 | 9.4 |
| 20 | 1.5 | 6 |

That is why a crowd needs a gate that [calls phones one by one](#a-crowd-or-a-roll-call).

**When something is wrong**, `noctule.preflight()?.advice` says what to do, such as "Disconnect your headphones".
If a phone call or another app takes the microphone, listening waits and goes on by itself;
`noctule.listeningInterruption` tells you while it waits.

**Texts are not secret or signed.** Anyone nearby can read, send or replay one. For tickets and attendance, use
[tokens](#tickets-and-attendance).

| Module | Type | Status |
|---|---|---|
| `noctule-core` | Kotlin/JVM | Wire format, contracts and session state machines. |
| `noctule-modem-ggwave` | Android library + NDK | `ggwave` v0.4.3 behind `AcousticModem`. |
| `noctule-audio` | Android library, Kotlin only | Microphone, speaker, routing, volume and channel sensing. |
| `noctule-auth` | Android library | HMAC tokens and ACKs, key derivation and rotation, redemption policies and the replay ledger. |
| `noctule-android` | Android library (optional) | High-level `NoctuleClient` wrapper wiring all four modules into a simple API. |
| [`flutter`](flutter/README.md) | Flutter package | The same calls as `NoctuleClient`, for Dart. |
| [`react-native`](react-native/README.md) | React Native package | The same calls as `NoctuleClient`, for TypeScript. |
| `noctule-demo` | Android app | Small Kotlin test APK (`io.github.aman0007.noctule.demo`) for testing between two phones. |
| `noctule-eeko` | Android app | [The Noctule app](noctule-eeko/README.md): texts, tickets, crowds and roll calls, shown by two cartoon bats. Uses the modules without `NoctuleClient`. |
| `website` | Website | [Every use case, live](website/README.md), with the same bats and the same modem, and the app to download. [Open it](https://aman0-007.github.io/noctule/). |

## Using in your Android app

> **v0.1.0 has a playback bug:** it never uses its preferred playback mode, and `RoutePolicy.ForceSpeaker` can stall.
> It also has no `send` and `messages`. Until the next release, use commit `d8b3b0e372` in place of `v0.1.0`.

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

#### Tickets and attendance

```kotlin
dependencies {
    implementation("com.github.aman0-007.noctule:noctule-android:d8b3b0e372")
}
```

```kotlin
val noctule = NoctuleClient(context) // call noctule.close() when done

// Sender phone (request RECORD_AUDIO first)
val result = noctule.sendToken(tokenKey)

// Validator phone
noctule.listen(keys = issuerKeyRing, domainId = 0x1234).collect { event ->
    when (event) {
        is ResponderEvent.Accepted -> admit(event.subjectId) // the number the ticket was made for
        is ResponderEvent.Rejected -> refuse(event.subjectId, event.status)
        else -> Unit
    }
}
```

#### A crowd or a roll call

Phones that wait stay silent until they are called, so they do not talk over each other.

```kotlin
// Every student's or visitor's phone
val result = noctule.waitForCall(tokenKey)

// Teacher: call a list of people, and see who is there
noctule.rollCall(issuerKeyRing, domainId = 0x1234, subjectIds = classList).collect { event ->
    when (event) {
        is RollCallEvent.Calling -> show("Calling ${event.subjectId}")
        is RollCallEvent.Answered -> if (event.status == AckStatus.VERIFIED) markPresent(event.subjectId)
        is RollCallEvent.Missing -> markAbsent(event.subjectId)
    }
}

// Gate: admit whoever is waiting, without a list
noctule.admitCrowd(issuerKeyRing, domainId = 0x1234).collect { event -> /* same events as listen */ }
```

In a simulation, a gate admitted 20 waiting phones in 2 minutes 26 seconds. A roll call takes about 3.5 seconds
for each phone that is there.

#### Pick only the module you need

`noctule-audio`, `noctule-auth`, and `noctule-modem-ggwave` do not depend on each other — each depends only on `noctule-core`:

```kotlin
dependencies {
    implementation("com.github.aman0-007.noctule:noctule-core:d8b3b0e372")         // JVM or Android, standalone
    implementation("com.github.aman0-007.noctule:noctule-modem-ggwave:d8b3b0e372") // modem + noctule-core only
    implementation("com.github.aman0-007.noctule:noctule-audio:d8b3b0e372")        // audio + noctule-core only
    implementation("com.github.aman0-007.noctule:noctule-auth:d8b3b0e372")         // auth + replay DB + noctule-core only
}
```

### Via GitHub Packages (requires a GitHub token with `read:packages`)

All 5 library modules are also published as `io.github.aman0007.noctule:<module>:<version>` when a `v*` tag is pushed via `.github/workflows/publish.yml`:

```kotlin
maven {
    url = uri("https://maven.pkg.github.com/aman0-007/noctule")
    credentials {
        username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_ACTOR")
        password = providers.gradleProperty("gpr.key").orNull ?: System.getenv("GITHUB_TOKEN")
    }
}
```

### Before you ship

- [ ] Ask for the microphone when it is needed, and say why. Google Play wants that in your privacy policy too.
- [ ] Listen only while your screen is visible. In the background, Android gives apps silence unless they run a
      foreground service of type `microphone`.
- [ ] Handle every result: show `audioProblem?.advice`, and offer another way in, such as a QR code.
- [ ] Make issuer keys on your server, one for each event or route and day. Never put one in the app you publish.
- [ ] Give every ticket its own `subjectId`, and check a cancelled one against your own list.
- [ ] Try it with your own phones, in the real place. Range and phone models are not measured yet: in the first
      tests, about 20 cm was the most.

### Publishing a release on JitPack

1. Push a version tag (or create a GitHub Release):
   ```bash
   git tag v0.1.0
   git push origin v0.1.0
   ```
   *(This also triggers `.github/workflows/publish.yml` to publish to GitHub Packages.)*
2. Open https://jitpack.io, enter `aman0-007/noctule`, click **Look up**, and click **Get it** next to the tag.
3. Build configuration lives in `jitpack.yml` (OpenJDK 21, Android SDK 36, NDK `28.2.13676358`, CMake `3.22.1`; excludes the two apps).
4. Optional: add a GitHub webhook to `https://jitpack.io/api/webhooks` (`application/json`) to build snapshots on push.

To test publishing locally from this repo:

```bash
./gradlew publishToMavenLocal
```

## Building and testing

```
./gradlew :noctule-core:test    # needs a JDK only
./gradlew assembleDebug       # needs the Android SDK, platform 36, NDK 28.2 and CMake 3.22.1

# Real ggwave through the real JNI bridge, on the JVM. Also needs a host C++ compiler and cmake.
./gradlew :noctule-modem-ggwave:testDebugUnitTest
# The C++ layer under address, undefined-behaviour and thread sanitizers.
./gradlew :noctule-modem-ggwave:nativeTestMemory :noctule-modem-ggwave:nativeTestThread
# The same JVM test suite on a device or emulator.
./gradlew :noctule-modem-ggwave:connectedDebugAndroidTest

# Channel sensor against real ggwave bursts, plus routing, volume and playback logic, on the JVM.
./gradlew :noctule-audio:testDebugUnitTest
# Real AudioRecord and AudioTrack. Tests that capture are skipped unless RECORD_AUDIO is granted to
# io.github.aman0007.noctule.audio.test, and the denied-permission test only runs without it.
./gradlew :noctule-audio:connectedDebugAndroidTest

# Authentication, including real sessions over a simulated channel. Then the Room ledger on a device.
./gradlew :noctule-auth:testDebugUnitTest
./gradlew :noctule-auth:connectedDebugAndroidTest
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
  To share redemptions, upload `noctule.replayStore.unsynced(limit)`, and on the other gates pass each one to
  `redeem(redemption, RedemptionPolicy.MultiUse)`, then `markSynced`.
- **Syncing.** With `NoctuleConfig(keepReplayUntilSynced = true)`, or `RoomReplayStore` on its own, every redemption is
  kept until `markSynced` is called. Turn it off if you do not sync, or the database only grows.
- **Keys are yours to store.** The SDK never saves a key, and wipes its own copies from memory on `close()` as
  far as the JVM allows. Encrypt stored keys with a key from the Android Keystore, and exclude them from backups.
  Put issuer keys only on validators and your server: a stolen one can make any ticket in its scope. Scope them
  to a route and a day.
- **Validator clocks must be right.** A wrong clock refuses good tickets as expired, or accepts old ones.

## R8

Nothing to add: the libraries carry the rules they need. `noctule-modem-ggwave` keeps the class its native code
looks up by name, and Room, which `noctule-auth` uses, keeps its generated database. `noctule-core` and
`noctule-audio` use no reflection or JNI, so they need none.
