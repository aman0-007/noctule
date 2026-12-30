# Before you go live

## Checklist

- [ ] **Try it for real.** Use your own phones, in the real place. In our first tests about 20 cm was the most.
- [ ] **Have a plan B**, such as a QR code, for phones that do not get through.
- [ ] **Explain the microphone.** Ask when it is needed and say why. Google Play wants it in your privacy policy too.
- [ ] **Listen only while your screen is visible.** Hidden apps get silence, unless they run a foreground service of
      type `microphone`.
- [ ] **Show what went wrong.** Every error comes with a sentence for the user, such as "Disconnect your headphones".

And if you use tickets or attendance:

- [ ] **Make issuer keys on your server**, one for each event, or for each route and day.
- [ ] **Never put an issuer key in an app that you publish.** Whoever has it can make any ticket.
- [ ] **Give every ticket its own `subjectId`**, and check cancelled ones against your own list.
- [ ] **Check that the gate's clock is right.** A wrong one refuses good tickets, or accepts old ones.

## What it cannot stop

Noctule makes cheating harder, not impossible.

- **Live calls.** Someone can pass the sound on through a phone call. Recordings do not work for long, because every
  sound is refused 60 to 90 seconds after it was made. Challenges refuse recordings at once.
- **Copied tickets at two offline gates.** Gates do not know about each other. Until they sync, each one lets the same
  ticket in once.
- **Forged room signals.** Every phone that can check a room signal can also make one. Do not trust "I was there"
  from a student's phone. Have the phone upload what it heard, and check it on your server.
- **Reading texts.** Texts are neither secret nor signed.

## One-time tickets and passes

| | Kotlin | Flutter | React Native |
|---|---|---|---|
| Lets each ticket in **once** (default) | `RedemptionPolicy.SingleUse` | `singleUse: true` | `singleUse: true` |
| Lets the holder **come back** | `RedemptionPolicy.MultiUse` | `singleUse: false` | `singleUse: false` |

With a pass, a copy on another phone gets in too. A one-time ticket stays used until its issuer key ends, and a
day longer, so do not give its `subjectId` to someone else.

`noctule-auth` used alone, without `NoctuleClient`, starts with `MultiUse`.

## Syncing several gates

1. Turn on keeping: `NoctuleConfig(keepReplayUntilSynced = true)`, or `keepUntilSynced: true` in Flutter and React
   Native. Do this only if you sync, or the list of used tickets grows forever.
2. Upload what `unsynced` gives you. In Kotlin it is in `noctule.replayStore`.
3. Call `markSynced` when your server has it.
4. In Kotlin, tell the other gates with `noctule.replayStore.redeem(redemption, RedemptionPolicy.MultiUse)`.

## Storing keys

Noctule never saves a key. Encrypt the ones that you store with a key from the Android Keystore, and keep them out
of backups.
