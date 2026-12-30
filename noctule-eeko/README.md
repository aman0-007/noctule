<p align="center">
  <img src="../docs/brand/eep.svg" alt="Eep, an orange bat, shouting" width="220">
  <img src="../docs/brand/eeko.svg" alt="Eeko, a teal bat, listening" width="220">
</p>

# The Noctule app

Type a message on one phone, and another phone hears it. No internet, no Bluetooth, no pairing. Two cartoon
bats show what happens to your words on the way. Every number, seal and note on the screen is the real one.

| Eep, who talks | Eeko, who listens |
|---|---|
| 1. Say something | 1. All ears: live sound from the microphone |
| 2. Letters to numbers | 2. I hear something: the notes that came in |
| 3. Seal it | 3. Notes to numbers |
| 4. Pack it, with spare bytes | 4. Nothing broken: the check sums match |
| 5. Numbers to notes | 5. The seal fits |
| 6. Eeeep! The sound plays | 6. Message for you |
| 7. It got there: Eeko answered by sound | |

If Eeko does not answer, Eep shouts again for about 20 seconds. Noise such as voices or keys does not wake Eeko up.

## Try it

1. Install Noctule on two phones. Turn off headphones on both.
2. On one, choose **Listen** and tap **Start listening**.
3. On the other, type a message and tap **Send**. Start with the phones about 30 cm apart.

Tap the picture to skip ahead. At the end, tap any numbered dot to look at that step again.

## What it uses

The SDK comes from JitPack, like in any other app: `GgwaveModem` for the notes and `AndroidPcmPort` for the
speaker and microphone. SDK tokens carry ticket numbers, not text, so the parcel layout is this app's own
([Packet.kt](src/main/kotlin/io/github/aman0007/noctule/eeko/Packet.kt)). It does not use the SDK's tokens or replay ledger.

- A message has room for 32 bytes: 32 English letters, or about 10 Hindi letters or 8 emoji.
- Messages are not secret. The seal key is in this repository, so the seal only shows how sealing works.

## Build

```bash
./gradlew :noctule-eeko:assembleRelease             # with the SDK from JitPack
./gradlew -PlocalSdk :noctule-eeko:assembleDebug    # with the SDK from this checkout
./gradlew -PlocalSdk :noctule-eeko:connectedDebugAndroidTest   # two simulated phones, real modem
```

Font: [Baloo 2](FONT-LICENSE.txt), SIL Open Font License.
