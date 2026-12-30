# Sonic Demo

Small Kotlin Android app for testing `sonic-sdk` between two phones over real speakers and microphones.

This app consumes the published SDK from **JitPack** (`com.github.aman0-007.sonic-sdk:sonic-android:v0.1.0`) via `SonicClient`, so building it requires no NDK or CMake.

> **Demo only:** uses a hardcoded test `IssuerKey` (`domainId = 0x1234`) so two phones can test immediately without a server. Never use a hardcoded key in production.

## Supported flows
- **Standard (`TOKEN → ACK`)**: Sender plays a signed token; Validator verifies it against `RoomReplayStore` (`SingleUse` or `MultiUse`) and replies with a signed ACK.
- **Challenge-Response (`CHALLENGE → TOKEN → ACK`)**: Validator taps **Issue Challenge**; Sender taps **Wait & Respond**, signs a token bound to that challenge, and waits for a signed ACK.
- **Broadcast (One-way)**: Sender broadcasts a token with `AckMode.None`; listener verifies without replying.

## Build locally
```bash
./gradlew :sonic-demo:assembleDebug    # debug APK
./gradlew :sonic-demo:assembleRelease  # R8-minified release APK (signed with debug key)
```

Outputs:
- `sonic-demo/build/outputs/apk/debug/sonic-demo-debug.apk`
- `sonic-demo/build/outputs/apk/release/sonic-demo-release.apk`
