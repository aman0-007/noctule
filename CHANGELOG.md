# Changes

## v0.3.0

- A ready-made screen for tickets and attendance, for Kotlin, Flutter and React Native. One call opens it, and it
  returns the result. Eep and Eeko show what the phone is doing: speaking, listening, or done.
- Phones hear each other from further away: in simulations about twice as far, and more with voices or music
  around. Faint repeats are added up until they can be read.
- The sound has softer edges, with less that people could hear.
- Works together with phones that have v0.2.1.

## v0.2.1

- On Maven Central, npm and pub.dev, so JitPack is no longer needed. The Kotlin library is now
  `io.github.aman0-007:noctule-android:0.2.1`. The code is the same as in v0.2.0.

## v0.2.0

**New**

- Texts: `send` and `messages`, up to 280 bytes, with long ones sent in parts.
- Packages for [Flutter](https://github.com/aman0-007/noctule/blob/main/flutter/README.md) and
  [React Native](https://github.com/aman0-007/noctule/blob/main/react-native/README.md), for Android.
- Crowds and roll calls: a gate calls waiting phones one by one.
- Sounds repeat until they are answered, louder each time and slower if needed, with live progress.
- Plain advice when something is wrong, such as "Disconnect your headphones".
- Listening goes on by itself after a phone call.
- Apache 2.0 licence.

**Fixed**

- Sound could fail to play, or stall when it was forced to the speaker.
- Background noise kept phones from sending.
- Closing the client while it was in use.

**Changed**

- The project is now called Noctule. The coordinates are `com.github.aman0-007.noctule`, and `SonicClient` is
  `NoctuleClient`.

**Good to know**

- Android 8 or newer only. There is no iPhone version yet.
- About 20 cm was the most in the first tests, and few phone models have been tried.

## v0.1.0

First version, under the name Sonic SDK. Do not use it: it can fail to play sound.
