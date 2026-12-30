# Developer test app

A plain app for checking the SDK between two phones, with logs. If you only want to see Noctule work, get
[the Noctule app](../noctule-eeko/README.md) instead.

| Button | What it checks |
|---|---|
| **Standard** | One phone sends a ticket, the other checks it and answers |
| **Challenge** | The gate asks a new question each time, so a recording does not work |
| **Broadcast** | One phone plays a signed signal, the others hear it and stay silent |

It uses `NoctuleClient` from Maven Central, like any other app, so you need no NDK or CMake:

```bash
./gradlew :noctule-demo:assembleDebug
```

The APK is then in `noctule-demo/build/outputs/apk/debug`.

**Only for testing.** Its key is in the code, so anyone can make its tickets. A real app gets keys
[from a server](../docs/KEYS.md).
