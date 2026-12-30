# Noctule for Flutter

Texts and offline tickets between nearby phones, over near-ultrasonic sound. No internet, Bluetooth or pairing.

**Android only** (8 or newer). There is no iPhone version of the SDK yet; there, calls fail with
`NoctuleErrorCode.unsupported`. Phones with Flutter, React Native and Kotlin apps understand each other.

## Set up

```yaml
# pubspec.yaml
dependencies:
  noctule:
    git:
      url: https://github.com/aman0-007/noctule
      path: flutter
```

```kotlin
// android/app/build.gradle.kts
minSdk = 26
```

Tested with Flutter 3.50.

If Gradle cannot find `com.github.aman0-007.noctule`, your project only allows repositories from its settings file.
Add `maven("https://jitpack.io")` there.

## Texts

```dart
import 'package:noctule/noctule.dart';

final noctule = Noctule.instance;

if (!await noctule.requestMicrophone()) return;

// Hear texts. Cancel the subscription when your screen closes.
final subscription = noctule.messages().listen(
  (text) => print('Heard $text'),
  onError: (error) => print(error.message), // For example "Disconnect your headphones."
);

// Send one.
final result = await noctule.send('Hello', onProgress: (it) => print('Try ${it.attempt}'));
if (result.status == SendStatus.delivered) print('Someone heard it');
```

Anyone nearby can read or send texts. For anything that matters, use tickets.

## Tickets and attendance

```dart
// On the visitor's phone. Your server made this key for ticket 42.
final key = TokenKey.fromJson(jsonFromYourServer);
final result = await noctule.sendToken(key);
if (result.status == TicketStatus.verified) print('Welcome!');

// On the organiser's phone.
final gate = noctule.listen([issuerKey]).listen((event) {
  if (event.type == GateEventType.accepted) print('Let in ${event.subjectId}');
  if (event.type == GateEventType.alreadyUsed) print('Ticket ${event.subjectId} was already used');
});
```

[How a server makes keys](../docs/KEYS.md). `noctule.deriveKey` does the same on a phone, for tests.

| You want to | Organiser | Visitor |
|---|---|---|
| Check one person at a time | `listen` | `sendToken` |
| Let a crowd in | `admitCrowd` | `waitForCall` |
| Take attendance from a list | `rollCall` | `waitForCall` |
| Refuse recordings | `listenForChallenges` | `respondToChallenge` |
| Tell a whole room something signed | `sendToken` with a broadcast key | `listen` with the same key |

To upload who came, use `configure(keepUntilSynced: true)`, then `unsynced()` and `markSynced(...)`.

## Good to know

- The microphone does one thing at a time. Only `send` works during `messages`; anything else fails with `busy`.
- `stop()` turns everything off. Listen only while your screen is visible, because Android gives apps in the
  background silence.
- Hold the phones close. About 20 cm was the most in the first tests, and few phone models have been tried.
- Read [the security notes](../README.md#security-what-the-app-must-handle) before you use tickets for real.

[example](example) is a small app with texts, tickets and a gate.
