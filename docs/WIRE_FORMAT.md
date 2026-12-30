# Wire format v1

All integers are big-endian. `noctule-core` implements this layout and `noctule-auth` the
MACs.

| Offset | Field | Notes |
|---|---|---|
| 0 | `version:2`, `type:4`, `flags:2` | Version is 1. Senders set flags to 0 in v1; receivers preserve and MAC-verify them. |
| 1-2 | `domainId` | Venue or issuer |
| 3... | body | Fixed size for each type |
| last 2 | CRC-16/CCITT-FALSE | Covers every preceding byte. Poly `0x1021`, init `0xFFFF`, xorOut `0x0000`; `"123456789"` gives `0x29B1`. |

| Type | Code | Frame bytes | Body |
|---|---|---|---|
| TOKEN | 1 | 24 | `window(1) subjectId(6) nonce(4) mac(8)` |
| ACK | 2 | 12 | `status(1) mac(6)` |
| CHALLENGE | 3 | 12 | `nonce(7)` |
| TEXT | 4 | 24 | `info(1) nonce(2) text(16)` |
| TEXT_LONG | 5 | 44 | `info(1) nonce(2) text(36)` |
| TEXT_ACK | 6 | 12 | `digest(7)` |
| CALL | 7 | 12 | `turns(1) subjectId(6)` |
| HELLO | 8 | 12 | `zero(1) subjectId(6)` |
| TEXT_PART | 9 | 44 | `info(1) nonce(2) position(1) bytes(35)` |

Type codes 0 and 10-15 are reserved.

ACK status: 1 verified, 2 already redeemed, 3 expired, 4 denied. Receivers ignore unknown codes.

The CRC only detects noise. It is not a security check.

## Time window

`bucket = floor(unixSeconds / 30)`. The wire carries its low byte, which repeats about every 2 h 8 min.
The verifier finds the full bucket within one bucket of its own clock and uses all 64 bits in the MAC.

## MAC inputs

```
key      = HKDF-SHA256(ikm = issuerKey, salt = 32 zero bytes, info = purpose || domainId:u16 || subjectId:u48, 32 bytes)
tokenMac = HMAC-SHA256(key, "sonic/v1/token" || frame[0..2] || bucket:u64 || frame[4..13])[0..7]
ackMac   = HMAC-SHA256(key, "sonic/v1/ack" || ackFrame[0..3] || tokenFrame[0..23])[0..5]
```

Byte ranges are inclusive and labels are ASCII. `purpose` is `sonic/v1/ticket` or `sonic/v1/broadcast`.
`frame[0..2]` is the header and `domainId`, `frame[4..13]` the `subjectId` and nonce, and `ackFrame[0..3]` the
header, `domainId` and status. `issuerKey` is at least 32 bytes, and scoped to a route and day.

The two purposes share one frame type. A verifier accepts only the purpose it was set up for, because
the other one uses unrelated keys.

### Test vectors

`issuerKey = 000102...1f`, `domainId = 0x1234`, `subjectId = 0x0102030405ab`, `nonce = 0xdeadbeef`,
`bucket = 58887360` (Unix time 1766620800), ACK status verified.

| | Ticket | Broadcast |
|---|---|---|
| key | `9763fe4620fffc7eb09a7e7ed05cb2dd`<br>`e2eada7720cf3854ea5b6808d96f7d72` | `7dcb64299a07e3c0dc1a7955239c4a81`<br>`624629a5ec5ee3d29cab21e2008670f1` |
| token frame | `441234c00102030405abdeadbeef0b7595f98ca5eb9c14c0` | `441234c00102030405abdeadbeef20a06e67c9abe3f2f7eb` |
| ACK frame | `481234013e939f543f115d92` | `4812340110c84b0e6a5043a6` |

## Challenge-response (optional)

An opt-in flow uses the existing `CHALLENGE`, `TOKEN` and `ACK` frames:

```
Responder --- CHALLENGE (12 B) ---> Sender
Responder <--- TOKEN    (24 B) ---- Sender
Responder --- ACK       (12 B) ---> Sender
```

The response token uses a domain-separated MAC label covering the full encoded `CHALLENGE` frame:

```
challengeTokenMac = HMAC-SHA256(key, "sonic/v1/token-challenge" || challengeFrame[0..11] || tokenFrame[0..2] || bucket:u64 || tokenFrame[4..13])[0..7]
```

`ackMac` is unchanged and covers the full encoded response token frame. Because the MAC label differs,
pre-recorded regular tokens cannot satisfy a challenge and challenge responses are rejected by regular
verifiers.

With the same test inputs above and `challengeNonce = a1b2c3d4e5f607`
(`challengeFrame = 4c1234a1b2c3d4e5f607982e`):

| | Ticket | Broadcast |
|---|---|---|
| challenge token frame | `441234c00102030405abdeadbeef479ab573d6615ba74e49` | `441234c00102030405abdeadbeefc176fae087e8e1f533f5` |
| ACK frame | `4812340169594b1b8799441b` | `48123401fe28666ec8084673` |

## Text messages

Plain texts, with no MAC. Anyone nearby can read, send or replay one. `domainId` holds the channel.

- `info`: the top bit asks for a reply, the next bit is 0, and the low 6 bits hold the length of the text in bytes.
- `nonce`: random for each message. Repeats of the same message keep it, so receivers can drop them.
- `text`: UTF-8, padded with zeros. A text of up to 16 bytes uses `TEXT`, a longer one `TEXT_LONG`.
- `digest`: the first 7 bytes of the SHA-256 of the whole text frame, CRC included.

"Hi" on channel 1 with nonce `abcd`, asking for a reply, is
`50000182abcd48690000000000000000000000000000e06f`. The reply starts with `58000163bb29221de55a`, then its CRC.

The first reply starts `ackTurnaround` after the text. Replies to repeats start up to 80 ms later, at random, so that
two listeners do not drown each other out every time.

Receivers that only know tokens ignore these types, and text receivers ignore tokens.

A text over 36 bytes goes out as 2 to 8 `TEXT_PART` frames, each repeated until it is answered with its own
`TEXT_ACK`. All parts share the nonce. The top half of
`position` is the part's index, from 0, and the bottom half the number of parts. Listeners join
the bytes and show the text only when every part has arrived.

## Calling phones one by one

`CALL` and `HELLO` are not signed. They only decide who speaks next: admission still needs a signed `TOKEN`.

```
Gate  --- CALL turns=4 ----------> everyone who waits
Phone --- HELLO subject=A -------> gate      in turn 0, 1, 2 or 3, picked at random
Gate  --- CALL turns=0 subject=A-> A alone
A     --- TOKEN -----------------> gate
Gate  --- ACK -------------------> A
```

A turn lasts the airtime of a 12-byte frame plus 150 ms, and the first one starts `ackTurnaround` after the call.
The gate offers 4 to 32 turns, more when the last ones were busy. A roll call skips the first two steps, because
the gate already knows the names.

## Token lifecycle at a validator

| When the token arrives | Answer |
|---|---|
| First time, within one bucket of the validator's clock | `VERIFIED` |
| Again within `ResponderConfig.duplicateWindow` (60 s) | The first ACK again, from memory |
| Again later, up to about an hour from its bucket | `ALREADY_REDEEMED` |
| Never redeemed, and outside the allowed skew by up to about an hour | `EXPIRED` |
| Older than that, or a wrong MAC | Silence |

Whether a token counts as redeemed depends on the validator's `RedemptionPolicy`:

| Policy | A redemption uses up | For |
|---|---|---|
| `MultiUse` (default) | `(domainId, subjectId, nonce)`: that token | Passes and broadcasts |
| `SingleUse` | `(domainId, subjectId)`: the whole ticket, until its issuer key's `validUntil` | Tickets that admit once |

The duplicate window comes before the ledger and matches whole tokens. So the same token sent again after a
lost ACK gets its `VERIFIED` ACK again under both policies, while under `SingleUse` a new token for the same
ticket gets `ALREADY_REDEEMED` at once.

60 s is much longer than a sender keeps trying with default settings, which is 20 s.

## Limits of the MACs

- **Broadcasts are symmetric.** Whoever can verify a broadcast can also forge one, and pass the key on.
- **Validators are independent.** Until they share redemptions, each admits the same ticket or token once.
- **Sound can be relayed.** Nothing here measures distance.

The [README](../README.md#security-what-the-app-must-handle) says what an app should do about each.

## Timing

Both ends must use the same values (`LinkTiming`). Backoff is tuned separately in `SessionConfig`.

`selfEchoTail (120 ms) <= ackTurnaround (200 ms) < idleGuard (300 ms)`

A sender repeats until it is answered or its time is over. Each repeat is louder, and from the third one every
other repeat uses the slower `ROBUST` profile. Listeners hear both and answer in the profile they heard.

`ackTurnaround` runs from when the modem delivers a token, so a modem must not deliver a payload before
its burst has ended. Raw `ggwave` does, by up to 94 ms; `noctule-modem-ggwave` corrects for it.

The second rule stops a waiting sender from mistaking the gap between a token and its ACK for a free channel.

## Echo tolerance

Simulated `ggwave` v0.4.3 decodes out of 20, for 24-byte fixed-length frames at -6 dB broadband SNR.
DRR is the direct-to-reverberant ratio. These are not measurements from real phones.

| Profile | Airtime | No echo | RT60 0.5 s, DRR 6 dB | RT60 0.5 s, DRR 0 dB | RT60 0.8 s, DRR 0 dB |
|---|---|---|---|---|---|
| ROBUST | 2.11 s | 20 | 20 | 18 | 17 |
| BALANCED | 1.41 s | 20 | 20 | 15 | 6 |
| FAST | 0.70 s | 20 | 20 | 5 | 5 |
