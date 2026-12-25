# Two-phone test

`sonic-bench` checks real speakers, microphones and the native modem on ARM. It has no security: every
token is accepted.

## Install

```
./gradlew :sonic-bench:assembleRelease
adb devices
adb -s <phone-1> install -r sonic-bench/build/outputs/apk/release/sonic-bench-release.apk
adb -s <phone-2> install -r sonic-bench/build/outputs/apk/release/sonic-bench-release.apk
```

The release build is minified, so it also tests the R8 rules. If something looks wrong, repeat it with
`sonic-bench/build/outputs/apk/debug/sonic-bench-debug.apk`. Both are signed with the debug key of the
machine that built them. If Android reports a signature mismatch, run `adb uninstall dev.sonicsdk.bench`.

## Before starting

- Turn Bluetooth off and unplug headsets on both phones. End any calls and turn off Do Not Disturb.
- Open the app on both, allow the microphone, and check that the log says `Native modem OK`.
- Phone A is **Sender**, phone B is **Validator**. Leave both on **BALANCED** and **BlockOnHeadset**.
- Keep the app on screen: it stops when it is hidden.

## Five minutes

On both phones, set the last picker to the step's name first. It marks the log and restarts the tally.

| Step | Do | Look for |
|---|---|---|
| **0.3 m** | 5 sends, speakers roughly facing | 5/5 verified |
| **1 m** | 5 sends | Mostly verified on the first burst |
| **3 m** | 5 sends. If most fail, 5 more on **ROBUST**, set on both phones | How far it reaches |
| **Headset** | On the sender, plug in or pair a headset and send. Switch to **ForceSpeaker** and send twice. Unplug it | `AudioRouteBlocked`, then either verified or blocked, but no sound in the headset. Media volume is unchanged afterwards |
| **Noise** | At 1 m, 5 sends with music or talk playing nearby | Tally compared with the quiet 1 m step |

With time left, swap roles and repeat 1 m: phones differ a lot in speaker and microphone treble.

## Sending the results

Tap **Share log** on both phones, or run:

```
adb -s <phone-1> logcat -d -v time -s SonicBench:I AndroidRuntime:E > phone-1.txt
adb -s <phone-2> logcat -d -v time -s SonicBench:I AndroidRuntime:E > phone-2.txt
```

Add anything the log cannot know: phone cases, room size, and whether anyone, or a pet, could hear it.

## Reading the log

| Line | Meaning |
|---|---|
| `Heard 768 ms, peak SNR 24.1 dB` | Something in the modem's band. With no `RX` line after it on the validator, it was heard but not decoded |
| `AckTimeout`, and the validator shows nothing | The token never arrived: distance, volume or speaker |
| `AckTimeout`, and the validator shows `accepted` | The ACK was lost: the validator's speaker or the sender's microphone |
| `ChannelBusy` | The sender never heard a quiet channel, so it did not transmit |
| `RX ... again` | The ACK was missed once and resent |
| `capture timestamps false` | The phone gave no capture times, so echo rejection relies on estimates |
| `silenced true` | Android is feeding the app silence, usually because another app has the microphone |
