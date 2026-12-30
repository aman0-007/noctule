# Contributing

Thank you for helping! For a bug or an idea, [open an issue](https://github.com/aman0-007/noctule/issues/new/choose).
For a change, open a pull request. It is shared under the [Apache 2.0 licence](LICENSE), like the rest.

**Very welcome:** how far it works between your phones, and which models they are.

## Where things are

| Folder | What it is |
|---|---|
| `noctule-core` | Messages, tickets, crowds and the byte format, in plain Kotlin |
| `noctule-modem-ggwave` | Bytes to sound and back, in C++ |
| `noctule-audio` | Microphone, speaker, volume |
| `noctule-auth` | Keys, signatures, used tickets |
| `noctule-android` | `NoctuleClient`, which puts these together, and the bridge for Flutter and React Native |
| `flutter`, `react-native` | Packages with the same calls |
| `noctule-eeko` | The Noctule app |
| `noctule-demo` | A plain test app for developers |
| `website` | [The website](https://aman0-007.github.io/noctule/) |

## Build and test

You need JDK 21, and the Android SDK with platform 36, NDK 28.2 and CMake 3.22.1. `noctule-core` needs only the JDK.

```sh
./gradlew :noctule-core:test                               # logic
./gradlew testDebugUnitTest                                # everything that runs without a phone
./gradlew connectedDebugAndroidTest                        # on a phone or emulator
./gradlew :noctule-modem-ggwave:nativeTestMemory :noctule-modem-ggwave:nativeTestThread   # C++ memory and threads

./gradlew -PlocalSdk :noctule-eeko:assembleDebug           # the app, with your changes to the SDK

cd flutter && flutter test                                 # Flutter package
cd react-native && npm install && npm run typecheck && npm test   # React Native package
```

The microphone tests are skipped until the test app has the microphone permission.

## Make a release

1. Push a tag, such as `v0.2.0`. JitPack builds it when someone first asks for it, and `publish.yml` puts it on
   GitHub Packages.
2. Put the new version in the guides, in `flutter/android/build.gradle.kts`, in `react-native/android/build.gradle`
   and in the two apps.
3. Run the **Publish website** workflow. It updates the site and the app download.
