# Noctule for Flutter

Send texts and tickets between nearby phones with sound. No internet, no Bluetooth, no pairing.

<p align="center">
  <img src="https://raw.githubusercontent.com/aman0-007/noctule/main/docs/brand/app.gif" alt="Two phones pass a message with the Noctule app" width="480">
</p>

**Android 8 or newer only.** There is no iPhone version yet. On an iPhone, calls fail with the code `unsupported`.

## 1. Install

```sh
flutter pub add noctule
```

In `android/app/build.gradle.kts`:

```kotlin
android {
    defaultConfig {
        minSdk = 26
    }
}
```

Tested with Flutter 3.50.

## 2. Send your first message

Put this in `lib/main.dart`, run it on two phones, and hold them close. Each phone says hello, and shows what it hears.

```dart
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:noctule/noctule.dart';

void main() => runApp(const MaterialApp(home: HelloPage()));

class HelloPage extends StatefulWidget {
  const HelloPage({super.key});

  @override
  State<HelloPage> createState() => _HelloPageState();
}

class _HelloPageState extends State<HelloPage> {
  final noctule = Noctule.instance;
  StreamSubscription<String>? listening;
  String status = 'Say hello';

  @override
  void initState() {
    super.initState();
    listen();
  }

  Future<void> listen() async {
    if (!await noctule.requestMicrophone()) return show('Noctule needs the microphone');
    if (!mounted) return;
    listening = noctule.messages().listen(
          (text) => show('Heard: $text'),
          onError: (Object error) => show(error is NoctuleException ? error.message : '$error'),
        );
  }

  Future<void> sayHello() async {
    show('Sending…');
    try {
      final result = await noctule.send('Hello');
      show(result.status == SendStatus.delivered ? 'The other phone heard it' : 'Nobody replied. Hold the phones closer');
    } on NoctuleException catch (error) {
      show(error.message);
    }
  }

  void show(String text) {
    if (mounted) setState(() => status = text);
  }

  @override
  void dispose() {
    listening?.cancel(); // turns the microphone off
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => Scaffold(
        body: Center(child: Text(status, style: const TextStyle(fontSize: 28))),
        floatingActionButton: FloatingActionButton(onPressed: sayHello, child: const Icon(Icons.waving_hand)),
      );
}
```

That is all. The package brings the microphone permission with it.

### Useful options

| You want to | Write |
|---|---|
| Show "Trying again" | `send(text, onProgress: (it) => show('Try ${it.attempt}'))` |
| Reach many phones at once | `send(text, waitForReply: false)` |
| Keep trying for longer than 20 seconds | `send(text, tryFor: const Duration(minutes: 1))` |
| Check the phone before you start | `(await noctule.preflight())?.advice`, for example "Disconnect your headphones" |
| Know when a phone call pauses listening | `noctule.interruptions()` |
| Hear only your own app's texts | `noctule.configure(channel: 42)` |
| Get through in a hall that echoes | `noctule.configure(profile: SoundProfile.robust)`, on all phones. It is slower |
| Play more quietly | `noctule.configure(volume: 0.5)` |

Put all settings in one `configure` call, because each call starts from the defaults.

A text can hold 280 English letters, or about 90 Hindi ones. Long texts take about 4 seconds for each 35 letters.

## 3. Tickets and attendance

Two kinds of key make this work:

- The **issuer key** belongs to your event. Only your server and the gate have it.
- Each visitor's phone gets its own **ticket key**. [How your server makes them](https://github.com/aman0-007/noctule/blob/main/docs/KEYS.md).

### The quickest way: the ready-made screen

One screen for tickets and attendance. It slides up over your app, asks for the microphone, says what to do, and shows
how it went. Needs version 0.3.0 or newer.

<p align="center">
  <img src="https://raw.githubusercontent.com/aman0-007/noctule/main/docs/brand/screen.png" alt="The ready-made screen in four steps: a ticket is sent, accepted, checked at the gate, and a class is called" width="100%">
</p>

```dart
// On the visitor's phone
final result = await noctule.openScreen(NoctuleScreen.showTicket(ticket, title: 'Harbour Nights'));
if (result.status == ScreenStatus.verified) print('Welcome!');

// On the teacher's phone
final present = await noctule.openScreen(NoctuleScreen.takeAttendance([issuerKey], {1: 'Asha', 2: 'Ben'}));
print(present.subjectIds);
```

| On whose phone | Tickets | Attendance |
|---|---|---|
| Visitor or student | `showTicket` | `showPresence` |
| Staff or teacher | `checkTickets` | `takeAttendance` |

To use other colours or another language, define the same names as in
[`noctule_styles.xml`](https://github.com/aman0-007/noctule/blob/main/noctule-android/src/main/res/values/noctule_styles.xml)
and
[`noctule_strings.xml`](https://github.com/aman0-007/noctule/blob/main/noctule-android/src/main/res/values/noctule_strings.xml)
in the resources of your Android project.

### Or make your own screen

```dart
// On the visitor's phone, with the JSON from your server
final ticket = TokenKey.fromJson(json);
final result = await noctule.sendToken(ticket);
if (result.status == TicketStatus.verified) print('Welcome!');
```

```dart
// On the gate's phone
final gate = noctule.listen([issuerKey]).listen((event) {
  if (event.type == GateEventType.accepted) print('Let in ${event.subjectId}');
  if (event.type == GateEventType.alreadyUsed) print('Ticket ${event.subjectId} was used before');
});

await gate.cancel(); // when you are done
```

`subjectId` is your number for the ticket or person.

### Pick the one you need

| You want to | On the gate's phone | On the visitor's phone |
|---|---|---|
| Check one person at a time | `listen` | `sendToken` |
| Let a crowd in | `admitCrowd` | `waitForCall` |
| Take attendance from a list | `rollCall` | `waitForCall` |
| Refuse recordings | `listenForChallenges` | `respondToChallenge` |
| Tell a whole room something signed | `sendToken` with a broadcast key | `listen` with the same key |

Attendance, for example:

```dart
// On every student's phone
await noctule.waitForCall(ticket);

// On the teacher's phone. Takes about 3.5 seconds for each student who is there.
noctule.rollCall([issuerKey], classList).listen((event) {
  if (event.type == GateEventType.accepted) print('${event.subjectId} is here');
  if (event.type == GateEventType.missing) print('${event.subjectId} is missing');
});
```

A ticket lets someone in once. For a pass that may be used again, pass `singleUse: false`.

With several gates, upload the used tickets with `noctule.unsynced()` and `noctule.markSynced(…)`.
[How to sync gates](https://github.com/aman0-007/noctule/blob/main/docs/GOING_LIVE.md#syncing-several-gates).

To try tickets before your server is ready, `noctule.deriveKey(issuerKey, 42)` makes one on the phone.

## If something does not work

| What you see | What to do |
|---|---|
| `minSdkVersion … cannot be smaller than version 26` | Set `minSdk = 26`, as in step 1 |
| Nobody replies | Hold the phones within 20 cm, take off thick cases, and check that the other phone is listening |
| "Disconnect your headphones" | The sound must come from the phone's own speaker |
| Nothing is heard in the background | Android gives hidden apps silence. Listen while your screen is visible |
| Error `busy` | The microphone does one thing at a time. Only `send` works together with `messages`. `stop()` ends everything |

## Before you publish

Read [Before you go live](https://github.com/aman0-007/noctule/blob/main/docs/GOING_LIVE.md).

[The example app](https://github.com/aman0-007/noctule/blob/main/flutter/example) has texts, tickets and a gate.
