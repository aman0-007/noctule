# Noctule for React Native

Send texts and tickets between nearby phones with sound. No internet, no Bluetooth, no pairing.

<p align="center">
  <img src="https://raw.githubusercontent.com/aman0-007/noctule/main/docs/brand/app.gif" alt="Two phones pass a message with the Noctule app" width="480">
</p>

**Android 8 or newer only.** There is no iPhone version yet. On an iPhone, calls fail with the code `unsupported`.

## 1. Install

The package is not on npm yet. Until then, make a file from it once:

```sh
git clone --branch v0.2.0 https://github.com/aman0-007/noctule
cd noctule/react-native
npm pack
```

Then, in your app's folder:

```sh
npm install /path/to/noctule/react-native/react-native-noctule-0.2.0.tgz
```

In `android/build.gradle`:

```groovy
minSdkVersion = 26
```

Now build the app again with `npm run android`. It needs the new architecture, and does not work in Expo Go.
Tested with React Native 0.89.

## 2. Send your first message

Put this in `App.tsx`, run it on two phones, and hold them close. Each phone says hello, and shows what it hears.

```tsx
import { useEffect, useState } from 'react';
import { Button, Text, View } from 'react-native';
import { Noctule, type Listening } from 'react-native-noctule';

export default function App() {
  const [status, setStatus] = useState('Say hello');

  useEffect(() => {
    let listening: Listening | undefined;
    let open = true;
    Noctule.requestMicrophone().then((allowed) => {
      if (!open) return;
      if (!allowed) return setStatus('Noctule needs the microphone');
      listening = Noctule.messages(
        (text) => setStatus(`Heard: ${text}`),
        (error) => setStatus(error.message),
      );
    });
    return () => {
      open = false;
      listening?.stop(); // turns the microphone off
    };
  }, []);

  async function sayHello() {
    setStatus('Sending…');
    try {
      const { status } = await Noctule.send('Hello');
      setStatus(status === 'delivered' ? 'The other phone heard it' : 'Nobody replied. Hold the phones closer');
    } catch (error) {
      setStatus((error as Error).message);
    }
  }

  return (
    <View style={{ flex: 1, justifyContent: 'center', padding: 24, gap: 24 }}>
      <Text style={{ fontSize: 28, textAlign: 'center' }}>{status}</Text>
      <Button title="Say hello" onPress={sayHello} />
    </View>
  );
}
```

That is all. The package brings the microphone permission with it.

### Useful options

| You want to | Write |
|---|---|
| Show "Trying again" | `send(text, { onProgress: ({ attempt }) => show(attempt) })` |
| Reach many phones at once | `send(text, { waitForReply: false })` |
| Keep trying for longer than 20 seconds | `send(text, { tryForMs: 60_000 })` |
| Check the phone before you start | `(await Noctule.preflight())?.advice`, for example "Disconnect your headphones" |
| Know when a phone call pauses listening | `Noctule.interruptions(…)` |

A text can hold 280 English letters, or about 90 Hindi ones. Long texts take about 4 seconds for each 35 letters.

## 3. Tickets and attendance

Two kinds of key make this work:

- The **issuer key** belongs to your event. Only your server and the gate have it.
- Each visitor's phone gets its own **ticket key**. [How your server makes them](https://github.com/aman0-007/noctule/blob/main/docs/KEYS.md).

```ts
// On the visitor's phone, with the JSON from your server
const { status } = await Noctule.sendToken(ticket);
if (status === 'verified') console.log('Welcome!');
```

```ts
// On the gate's phone
const gate = Noctule.listen([issuerKey], ({ type, subjectId }) => {
  if (type === 'accepted') console.log('Let in', subjectId);
  if (type === 'alreadyUsed') console.log('Ticket', subjectId, 'was used before');
});

gate.stop(); // when you are done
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

```ts
// On every student's phone
await Noctule.waitForCall(ticket);

// On the teacher's phone. Takes about 3.5 seconds for each student who is there.
Noctule.rollCall([issuerKey], classList, ({ type, subjectId }) => {
  if (type === 'accepted') console.log(subjectId, 'is here');
  if (type === 'missing') console.log(subjectId, 'is missing');
});
```

A ticket lets someone in once. For a pass that may be used again, pass `singleUse: false`.

## If something does not work

| What you see | What to do |
|---|---|
| `minSdkVersion … cannot be smaller than version 26` | Set `minSdkVersion = 26`, as in step 1 |
| Error `unsupported` on an Android phone | Build the app again. Reloading JavaScript is not enough |
| Gradle cannot find `com.github.aman0-007.noctule` | Add `maven { url = uri("https://jitpack.io") }` where your project lists its repositories |
| Nobody replies | Hold the phones within 20 cm, take off thick cases, and check that the other phone is listening |
| "Disconnect your headphones" | The sound must come from the phone's own speaker |
| Nothing is heard in the background | Android gives hidden apps silence. Listen while your screen is visible |
| Error `busy` | The microphone does one thing at a time. Only `send` works together with `messages`. `stop()` ends everything |

## Before you publish

Read [Before you go live](https://github.com/aman0-007/noctule/blob/main/docs/GOING_LIVE.md).

[The example app](https://github.com/aman0-007/noctule/blob/main/react-native/example) has texts, tickets and a gate. Run `npm pack` in this folder, and then
`npm install` and `npm run android` in `example`.
