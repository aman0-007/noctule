# Noctule for Kotlin

Send texts and tickets between nearby phones with sound. You need Android 8 or newer on both phones.

## 1. Install

In `app/build.gradle.kts`:

```kotlin
android {
    defaultConfig {
        minSdk = 26
    }
}

dependencies {
    implementation("io.github.aman0-007:noctule-android:0.2.1")
}
```

It comes from Maven Central, which Android projects already use.
[All versions](https://github.com/aman0-007/noctule/releases).

## 2. Send your first message

Copy this activity, run it on two phones, and hold them close. Each phone says hello, and shows what it hears.

```kotlin
import android.Manifest
import android.os.Bundle
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.lifecycle.lifecycleScope
import io.github.aman0007.noctule.android.NoctuleClient
import io.github.aman0007.noctule.audio.audioProblem
import io.github.aman0007.noctule.core.session.SendResult
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

class HelloActivity : ComponentActivity() {
    private lateinit var noctule: NoctuleClient
    private lateinit var screen: TextView

    private val askForMicrophone = registerForActivityResult(RequestPermission()) { granted ->
        if (granted) start() else screen.text = "Noctule needs the microphone"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screen = TextView(this).apply {
            textSize = 32f
            text = "Tap to say hello"
            setOnClickListener { sayHello() }
        }
        setContentView(screen)
        noctule = NoctuleClient(this)
        askForMicrophone.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun start() {
        lifecycleScope.launch {
            noctule.messages()
                .catch { screen.text = it.audioProblem?.advice ?: "Listening stopped" }
                .collect { text -> screen.text = "Heard: $text" }
        }
    }

    private fun sayHello() {
        lifecycleScope.launch {
            screen.text = "Sending…"
            screen.text = when (noctule.send("Hello")) {
                SendResult.Delivered -> "The other phone heard it"
                SendResult.NoReply -> "Nobody replied. Hold the phones closer"
                SendResult.ChannelBusy -> "Too noisy. Try again"
                else -> noctule.preflight()?.advice ?: "Something went wrong"
            }
        }
    }

    override fun onDestroy() {
        noctule.close() // turns the microphone off
        super.onDestroy()
    }
}
```

That is all. A new Android Studio project already has everything else this needs. The microphone permission comes with
the library, and every call is safe on the main thread.

### Useful options

| You want to | Write |
|---|---|
| Show "Trying again" | `send(text, onProgress = { if (it.attempt > 1) show("Trying again") })` |
| Reach many phones at once | `send(text, waitForReply = false)` |
| Keep trying for longer than 20 seconds | `send(text, tryFor = 60.seconds)` |
| Check the phone before you start | `noctule.preflight()?.advice`, for example "Disconnect your headphones" |
| Know when a phone call pauses listening | `noctule.listeningInterruption` |
| Hear only your own app's texts | `NoctuleClient(context, NoctuleConfig(messages = MessageConfig(channel = 42)))` |
| Get through in a hall that echoes | `MessageConfig(profile = ModemProfile.ROBUST)`, on all phones. It is slower |
| Play more quietly | `NoctuleConfig(audio = AudioConfig(targetVolume = 0.5f))` |

A text can hold 280 English letters, or about 90 Hindi ones. Long texts take about 4 seconds for each 35 letters.

## 3. Tickets and attendance

Two kinds of key make this work:

- The **issuer key** belongs to your event. Only your server and the gate have it.
- Each visitor's phone gets its own **ticket key**. [How your server makes them](KEYS.md).

```kotlin
// The visitor's key, with the values from your server
val ticket = TokenKey(TokenPurpose.TICKET, domainId = 1, subjectId = 42, secret = Base64.decode(secret, Base64.DEFAULT))
```

`domainId` is your number for the event, and `subjectId` is your number for the ticket or person.

### The quickest way: the ready-made screen

One screen for tickets and attendance. It slides up over your app, asks for the microphone, says what to do, and shows
how it went. Needs version 0.3.0 or newer.

<p align="center">
  <img src="brand/screen.png" alt="The ready-made screen in four steps: a ticket is sent, accepted, checked at the gate, and a class is called" width="100%">
</p>

```kotlin
// In your activity. In Compose, use rememberLauncherForActivityResult instead.
private val gate = registerForActivityResult(OpenNoctuleScreen()) { result ->
    if (result == ScreenResult.Verified) show("Welcome!")
}

// When the visitor taps "Show ticket"
gate.launch(NoctuleScreen.ShowTicket(ticket, title = "Harbour Nights", subtitle = "Seat C14"))
```

| On whose phone | Tickets | Attendance |
|---|---|---|
| Visitor or student | `ShowTicket` | `ShowPresence` |
| Staff or teacher | `CheckTickets` | `TakeAttendance` |

Staff get `ScreenResult.Checked` with the numbers of everyone who was let in or is there:

```kotlin
val names = mapOf(1L to "Asha", 2L to "Ben")
gate.launch(NoctuleScreen.TakeAttendance(IssuerKeyRing(listOf(issuerKey)), domainId = 1, people = names))
```

To use other colours or another language, define the same names as in
[`noctule_styles.xml`](../noctule-android/src/main/res/values/noctule_styles.xml) and
[`noctule_strings.xml`](../noctule-android/src/main/res/values/noctule_strings.xml) in your app.

### Or make your own screen

```kotlin
// On the visitor's phone
when (val result = noctule.sendToken(ticket)) {
    SessionState.Verified -> show("Welcome!")
    is SessionState.Failed -> show("Not accepted: ${result.reason}")
    else -> Unit
}
```

```kotlin
// On the gate's phone
val keys = IssuerKeyRing(listOf(issuerKey))

noctule.listen(keys, domainId = 1).collect { event ->
    when (event) {
        is ResponderEvent.Accepted -> show("Let in ${event.subjectId}")
        is ResponderEvent.Rejected -> show("Ticket ${event.subjectId}: ${event.status}") // for example ALREADY_REDEEMED
        else -> Unit
    }
}
```

### Pick the one you need

| You want to | On the gate's phone | On the visitor's phone |
|---|---|---|
| Check one person at a time | `listen` | `sendToken` |
| Let a crowd in | `admitCrowd` | `waitForCall` |
| Take attendance from a list | `rollCall` | `waitForCall` |
| Refuse recordings | `listenForChallenges` | `respondToChallenge` |
| Tell a whole room something signed | `sendBroadcast` | `listen` with `TokenPurpose.BROADCAST` |

Attendance, for example:

```kotlin
// On every student's phone
noctule.waitForCall(ticket)

// On the teacher's phone. Takes about 3.5 seconds for each student who is there.
noctule.rollCall(keys, domainId = 1, subjectIds = classList).collect { event ->
    when (event) {
        is RollCallEvent.Calling -> show("Calling ${event.subjectId}")
        is RollCallEvent.Answered -> if (event.status == AckStatus.VERIFIED) markPresent(event.subjectId)
        is RollCallEvent.Missing -> markAbsent(event.subjectId)
    }
}
```

A ticket lets someone in once. For a pass that may be used again, add `policy = RedemptionPolicy.MultiUse`.

With several gates, upload the used tickets from `noctule.replayStore`.
[How to sync gates](GOING_LIVE.md#syncing-several-gates).

## If something does not work

| What you see | What to do |
|---|---|
| Gradle cannot find `noctule-android` | Check that `mavenCentral()` is in `settings.gradle.kts` |
| Nobody replies | Hold the phones within 20 cm, take off thick cases, and check that the other phone is listening |
| "Disconnect your headphones" | The sound must come from the phone's own speaker |
| Nothing is heard in the background | Android gives hidden apps silence. Listen while your screen is visible |
| An error about something already listening | The microphone does one thing at a time. Only `send` works together with `messages` |

## Before you publish

Read [Before you go live](GOING_LIVE.md). R8 and ProGuard need no extra rules.

## Only want a part of it, or use JitPack?

`noctule-android` brings everything. You can also use the parts alone, in the same way as the
[Noctule app](../noctule-eeko/README.md):

| Part | What it does |
|---|---|
| `noctule-core` | Messages, tickets and crowds, without Android |
| `noctule-modem-ggwave` | Turns bytes into sound and back |
| `noctule-audio` | Microphone, speaker and volume |
| `noctule-auth` | Keys, signatures and the list of used tickets |

```kotlin
implementation("io.github.aman0-007:noctule-audio:0.2.1")
```

The same library is on [JitPack](https://jitpack.io/#aman0-007/noctule), with another address. The version starts with a `v`:

```kotlin
// settings.gradle.kts, under repositories
maven("https://jitpack.io")

// app/build.gradle.kts
implementation("com.github.aman0-007.noctule:noctule-android:v0.2.1")
```
