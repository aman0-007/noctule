# The Noctule app

Try everything Noctule can do, on two phones. No internet, no Bluetooth, no pairing. Two cartoon bats, Eep and
Eeko, show what happens on the way. Every number and note on the screen is real.

<p align="center"><a href="https://aman0-007.github.io/noctule/#app"><b>Download it for Android</b></a></p>

<p align="center">
  <img src="../docs/brand/app.gif" alt="Eep turns a message into notes and sings them. Eeko hears them and shows the message." width="560">
</p>

## Try it

1. Install the same version on both phones. Turn off headphones, and turn the volume up.
2. On one phone, choose **Listen** and tap **Start listening**.
3. On the other, type a message and tap **Send**. Hold the phones within 20 cm of each other.

If Android will not install it over an older one, remove that one first.

## What is in it

| Tab | What it does |
|---|---|
| **Talk** | Eep sends a text of up to 280 bytes: 280 English letters, or about 90 Hindi letters |
| **Listen** | Eeko hears it and answers |
| **Tickets** | Signed tickets, crowds, roll calls, live checks and room signals |

## Talk and listen

| Eep, who talks | Eeko, who listens |
|---|---|
| 1. Say something | 1. All ears: live sound from the microphone |
| 2. Letters to numbers | 2. I hear something: the notes that came in |
| 3. Number it, so that a repeat is not a new message | 3. Notes to numbers |
| 4. Pack it, with spare bytes | 4. Nothing broken: the check sums match |
| 5. Numbers to notes | 5. It's a new one |
| 6. Eeeep! The sound plays | 6. Message for you |
| 7. It got there: Eeko answered by sound | |

- If Eeko does not answer, Eep tries again, louder each time, and switches to a slower and clearer mode.
- A long text goes in several parts, and only the missing ones are repeated.
- After a phone call, or when another app gives the microphone back, listening goes on by itself.

Tap the picture to skip ahead. At the end, tap any numbered dot to look at that step again.

## Tickets

Pick the same game on both phones, then a different role on each.

| Game | One phone | The other |
|---|---|---|
| **Ticket** | Visitor: sends a signed ticket | Gate: checks it, and lets it in once |
| **Crowd** | Visitors: wait for their number | Gate: asks who is waiting and calls them one by one |
| **Roll call** | Students: wait for their number | Teacher: calls 1 to N and lists who is here |
| **Live check** | Visitor: answers the question | Gate: asks a new question each time, so a recording does not work |
| **Room signal** | Room: says which room it is | Phones: hear it and stay silent |

Give every visitor or student a different number.

## For developers

Most apps should use [`NoctuleClient`](../docs/KOTLIN.md), which does the same in fewer lines. This app uses the parts
of the SDK directly, as an example of that:

| File | SDK classes |
|---|---|
| [Radio.kt](src/main/kotlin/io/github/aman0007/noctule/eeko/Radio.kt) | `GgwaveModem`, `AndroidPcmPort`, `MicrophoneGuard`, `UltrasonicChannelSensor` |
| [Eeko.kt](src/main/kotlin/io/github/aman0007/noctule/eeko/Eeko.kt) | `MessageSession` |
| [Booth.kt](src/main/kotlin/io/github/aman0007/noctule/eeko/Booth.kt) | `SenderSession`, `ResponderSession`, `CallSession`, `GateSession`, `ChallengeSenderSession`, `ChallengeResponderSession`, `TokenSigner`, `TokenVerifier` |

- Messages are neither secret nor signed.
- The ticket key is in this repository and on every phone, so these tickets are only for playing. In a real
  app, only the gate and your server may have it.
- The gate forgets used tickets when you start again. A real gate keeps them with `RoomReplayStore`.

### Build

```bash
./gradlew :noctule-eeko:assembleRelease             # with the SDK from Maven Central
./gradlew -PlocalSdk :noctule-eeko:assembleDebug    # with the SDK from this checkout
./gradlew -PlocalSdk :noctule-eeko:connectedDebugAndroidTest   # two simulated phones, real modem
```

Font: [Baloo 2](FONT-LICENSE.txt), SIL Open Font License.
