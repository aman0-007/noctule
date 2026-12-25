# Wire format v1

All integers are big-endian. `sonic-core` implements this layout. The MAC inputs are a **draft** until
`sonic-auth` is implemented.

| Offset | Field | Notes |
|---|---|---|
| 0 | `version:2`, `type:4`, `flags:2` | Version is 1. Flags are 0 in v1. |
| 1-2 | `domainId` | Venue or issuer |
| 3... | body | Fixed size for each type |
| last 2 | CRC-16/CCITT-FALSE | Covers every preceding byte. Poly `0x1021`, init `0xFFFF`, xorOut `0x0000`; `"123456789"` gives `0x29B1`. |

| Type | Code | Frame bytes | Body |
|---|---|---|---|
| TOKEN | 1 | 24 | `window(1) subjectId(6) nonce(4) mac(8)` |
| ACK | 2 | 12 | `status(1) mac(6)` |
| CHALLENGE | 3 | 12 | `nonce(7)` |

Type codes 0 and 4-15 are reserved. The 44-byte `LONG` frame class is reserved for multi-frame Ed25519.

ACK status: 1 verified, 2 already redeemed, 3 expired, 4 denied. Receivers ignore unknown codes.

The CRC only detects noise. It is not a security check.

## Time window

`bucket = floor(unixSeconds / 30)`. The wire carries its low byte, which repeats about every 2 h 8 min.
The verifier finds the full bucket within one bucket of its own clock and uses all 64 bits in the MAC.

## MAC inputs (draft)

```
ticketKey = HKDF-SHA256(issuerKey, info = "sonic/v1/ticket" || subjectId)
tokenMac  = HMAC-SHA256(ticketKey, "sonic/v1/token" || frame[0..2] || bucket:u64 || subjectId || nonce)[0..7]
ackMac    = HMAC-SHA256(ticketKey, "sonic/v1/ack" || ackFrame[0..3] || tokenFrame[0..23])[0..5]
```

Byte ranges are inclusive. `issuerKey` is scoped to a route and day.

## Timing

Both ends must use the same values (`LinkTiming`). Backoff is tuned separately in `SessionConfig`.

`selfEchoTail (120 ms) <= ackTurnaround (200 ms) < idleGuard (300 ms)`

`ackTurnaround` runs from when the modem delivers a token, so a modem must not deliver a payload before
its burst has ended. Raw `ggwave` does, by up to 94 ms; `sonic-modem-ggwave` corrects for it.

The second rule stops a waiting sender from mistaking the gap between a token and its ACK for a free channel.

## Echo tolerance

Simulated `ggwave` v0.4.3 decodes out of 20, for 24-byte fixed-length frames at -6 dB broadband SNR.
DRR is the direct-to-reverberant ratio. These are not measurements from real phones.

| Profile | Airtime | No echo | RT60 0.5 s, DRR 6 dB | RT60 0.5 s, DRR 0 dB | RT60 0.8 s, DRR 0 dB |
|---|---|---|---|---|---|
| ROBUST | 2.11 s | 20 | 20 | 18 | 17 |
| BALANCED | 1.41 s | 20 | 20 | 15 | 6 |
| FAST | 0.70 s | 20 | 20 | 5 | 5 |
