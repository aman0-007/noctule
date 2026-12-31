<p align="center">
  <a href="https://aman0-007.github.io/noctule/"><img src="docs/brand/social-preview.png" alt="Noctule. Phones that talk by sound. Eep, an orange bat, sings notes across the moon to Eeko, a teal bat." width="100%"></a>
</p>

<p align="center">
  <a href="https://github.com/aman0-007/noctule/actions/workflows/ci.yml"><img src="https://github.com/aman0-007/noctule/actions/workflows/ci.yml/badge.svg?branch=main" alt="Tests"></a>
  <a href="https://central.sonatype.com/artifact/io.github.aman0-007/noctule-android"><img src="https://img.shields.io/maven-central/v/io.github.aman0-007/noctule-android?label=Maven%20Central" alt="Version on Maven Central"></a>
  <a href="https://pub.dev/packages/noctule"><img src="https://img.shields.io/pub/v/noctule?label=pub.dev" alt="Version on pub.dev"></a>
  <a href="https://www.npmjs.com/package/react-native-noctule"><img src="https://img.shields.io/npm/v/react-native-noctule?label=npm" alt="Version on npm"></a>
  <a href="https://jitpack.io/#aman0-007/noctule"><img src="https://img.shields.io/jitpack/version/com.github.aman0-007/noctule?label=JitPack" alt="Version on JitPack"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/licence-Apache_2.0-blue" alt="Licence: Apache 2.0"></a>
  <img src="https://img.shields.io/badge/Android-8%2B-3ddc84" alt="Android 8 or newer">
</p>

<p align="center">
  <a href="https://aman0-007.github.io/noctule/"><b>See it live</b></a> ·
  <a href="https://aman0-007.github.io/noctule/#app"><b>Get the app</b></a> ·
  <a href="#add-it-to-your-app"><b>Add it to your app</b></a>
</p>

**Noctule lets nearby phones talk to each other with sound that is too high for most people to hear.**
It needs no internet, no Bluetooth and no pairing. Only a speaker and a microphone, which every phone has.

<p align="center">
  <img src="docs/brand/app.gif" alt="Two phones with the Noctule app. Eep turns 'Hi! Are you here?' into notes and sings them. Eeko hears the notes, checks them and shows the message." width="560">
</p>
<p align="center"><sub>The real app passing a real message, recorded in a simulated room. The orange bat is Eep, the teal one is Eeko.</sub></p>

## What you can build

| | Example |
|---|---|
| 💬 **Messages** | Send a short text to the phone next to you |
| 🎟️ **Tickets** | Let each visitor in once, even when the gate is offline |
| 🎓 **Attendance** | Call a class list and see who is in the room |
| 🚪 **Crowds** | Call waiting phones one by one, so that they do not talk over each other |
| 🏛️ **Room signals** | Tell every phone in a room where it is |

## Add it to your app

Pick what your app is made with. Each guide takes you from nothing to a first message.

| | Install | Send | |
|---|---|---|---|
| **Kotlin** | `implementation("io.github.aman0-007:noctule-android:0.2.1")` | `noctule.send("Hello")` | **[Kotlin guide →](docs/KOTLIN.md)** |
| **Flutter** | `flutter pub add noctule` | `noctule.send('Hello')` | **[Flutter guide →](flutter/README.md)** |
| **React Native** | `npm install react-native-noctule` | `Noctule.send('Hello')` | **[React Native guide →](react-native/README.md)** |

They all speak the same language, so a Flutter app can talk to a Kotlin app.

### Or use the ready-made screen

For tickets and attendance you do not have to design anything. One call opens this over your app, and returns the
result. It is in all three packages from version 0.3.0.

<p align="center">
  <img src="docs/brand/screen.png" alt="The ready-made screen in four steps: a ticket is sent, accepted, checked at the gate, and a class is called" width="100%">
</p>

### Where it is published

| | Package | |
|---|---|---|
| **Maven Central** | [`io.github.aman0-007:noctule-android`](https://central.sonatype.com/artifact/io.github.aman0-007/noctule-android) | For Kotlin |
| **pub.dev** | [`noctule`](https://pub.dev/packages/noctule) | For Flutter, with an [API reference](https://pub.dev/documentation/noctule/latest/) |
| **npm** | [`react-native-noctule`](https://www.npmjs.com/package/react-native-noctule) | For React Native |
| **JitPack** | [`com.github.aman0-007.noctule:noctule-android`](https://jitpack.io/#aman0-007/noctule) | For Kotlin, if you [already use JitPack](docs/KOTLIN.md#only-want-a-part-of-it-or-use-jitpack) |

All of them have the same version. [What changed in each one](CHANGELOG.md).

## How it works

1. Your text becomes numbers, and the numbers become notes between 15 and 19.5 kHz.
2. The other phone hears the notes and turns them back into text.
3. It sings back "got it". If no answer comes, the first phone tries again, louder and then slower.

Tickets are also signed, so nobody can make a fake one, and each one stops working after about a minute.

## Good to know

- **Android only**, version 8 or newer. There is no iPhone version yet.
- **Hold the phones close.** In our first tests about 20 cm was the most. Few phone models have been tried.
- **It is slow.** A short text takes a few seconds. Use it for texts and tickets, not for files.
- **Texts are not secret.** Anyone nearby can hear or send one. Use tickets for anything that matters.
- **It is new.** Try it with your own phones, in the real place, before you rely on it.

## More

| | |
|---|---|
| [Before you go live](docs/GOING_LIVE.md) | A checklist, and what the app must do to stay safe |
| [Making keys on a server](docs/KEYS.md) | For tickets and attendance |
| [The Noctule app](noctule-eeko/README.md) | The app in the picture above, and its code |
| [Sound format](docs/WIRE_FORMAT.md) | Every byte, for people who want to read it |
| [Contributing](CONTRIBUTING.md) | How the project is built and tested |
| [Logos and bats](docs/brand/README.md) | Pictures you can use when you write about Noctule |

## Licence

[Apache 2.0](LICENSE). Free to use, also in products that you sell. The sound format comes
from [ggwave](https://github.com/ggerganov/ggwave) by Georgi Gerganov.

<p align="center">
  <img src="docs/brand/logo-red-animated.svg" alt="" width="72">
  <img src="docs/brand/logo-blue-animated.svg" alt="" width="72">
</p>
<p align="center"><sub>A <a href="https://en.wikipedia.org/wiki/Common_noctule">noctule</a> is a real bat. Its calls are near the top of what people can hear.</sub></p>
