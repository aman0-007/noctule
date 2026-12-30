# Noctule for React Native

Texts and offline tickets between nearby phones, over near-ultrasonic sound. No internet, Bluetooth or pairing.

**Android only** (8 or newer). There is no iPhone version of the SDK yet; there, calls fail with the code
`unsupported`. Phones with React Native, Flutter and Kotlin apps understand each other.

## Set up

The package is not on npm yet. Until then, make the file once and add it to your app:

```sh
git clone https://github.com/aman0-007/noctule
cd noctule/react-native && npm pack
cd /path/to/your/app && npm install /path/to/noctule/react-native/react-native-noctule-0.1.0.tgz
```

```groovy
// android/build.gradle
minSdkVersion = 26
```

Then rebuild the app. It needs React Native's new architecture, and does not work in Expo Go. Tested
with React Native 0.89.
If Gradle cannot find `com.github.aman0-007.noctule`, your project only allows repositories from its settings file.
Add `maven { url = uri("https://jitpack.io") }` there.

## Texts

```tsx
import { Noctule } from 'react-native-noctule';

useEffect(() => {
  const listening = Noctule.messages(
    (text) => console.log('Heard', text),
    (error) => console.log(error.message), // For example "Disconnect your headphones."
  );
  return listening.stop;
}, []);

async function sayHello() {
  if (!(await Noctule.requestMicrophone())) return;
  const { status } = await Noctule.send('Hello', { onProgress: ({ attempt }) => console.log('Try', attempt) });
  if (status === 'delivered') console.log('Someone heard it');
}
```

Ask for the microphone before you listen. Anyone nearby can read or send texts. For anything that matters, use
tickets.

## Tickets and attendance

```ts
// On the visitor's phone. Your server made this key for ticket 42.
const { status } = await Noctule.sendToken(keyFromYourServer);
if (status === 'verified') console.log('Welcome!');

// On the organiser's phone.
const gate = Noctule.listen([issuerKey], ({ type, subjectId }) => {
  if (type === 'accepted') console.log('Let in', subjectId);
  if (type === 'alreadyUsed') console.log('Ticket', subjectId, 'was already used');
});
gate.stop();
```

[How a server makes keys](../docs/KEYS.md). `Noctule.deriveKey` does the same on a phone, for tests.

| You want to | Organiser | Visitor |
|---|---|---|
| Check one person at a time | `listen` | `sendToken` |
| Let a crowd in | `admitCrowd` | `waitForCall` |
| Take attendance from a list | `rollCall` | `waitForCall` |
| Refuse recordings | `listenForChallenges` | `respondToChallenge` |
| Tell a whole room something signed | `sendToken` with a broadcast key | `listen` with the same key |

To upload who came, use `configure({ keepUntilSynced: true })`, then `unsynced()` and `markSynced(...)`.

## Good to know

- The microphone does one thing at a time. Only `send` works during `messages`; anything else fails with `busy`.
- `stop()` turns everything off. Listen only while your screen is visible, because Android gives apps in the
  background silence.
- Hold the phones close. About 20 cm was the most in the first tests, and few phone models have been tried.
- Read [the security notes](../README.md#security-what-the-app-must-handle) before you use tickets for real.

[example](example) is a small app with texts, tickets and a gate. Run `npm pack` in this folder, then `npm install`
and `npm run android` in `example`.
