import assert from 'node:assert/strict';
import test from 'node:test';
import * as wire from '../js/wire.js';
import { attempt, hear, voice } from '../js/room.js';

const hex = (bytes) => Buffer.from(bytes).toString('hex');
const bin = (text) => Uint8Array.from(Buffer.from(text, 'hex'));
const issuer = Uint8Array.from({ length: 32 }, (_, i) => i);
const [domain, subject, bucket] = [0x1234, 0x0102030405ab, 58887360];
const nonce = bin('deadbeef');
const through = (bytes, room) => hear([{ pcm: voice(bytes).pcm }], room)[0]?.frame;

test('tickets match the test vectors in WIRE_FORMAT.md', async () => {
  for (const [purpose, token, ack, answer] of [
    ['ticket', '441234c00102030405abdeadbeef0b7595f98ca5eb9c14c0', '481234013e939f543f115d92', '441234c00102030405abdeadbeef479ab573d6615ba74e49'],
    ['broadcast', '441234c00102030405abdeadbeef20a06e67c9abe3f2f7eb', '4812340110c84b0e6a5043a6', '441234c00102030405abdeadbeefc176fae087e8e1f533f5'],
  ]) {
    const key = await wire.deriveKey(issuer, domain, subject, purpose);
    const made = await wire.newToken(key, domain, subject, { nonce, bucket });
    assert.equal(hex(made), token);
    assert.equal(hex(await wire.tokenAck(key, made, 1)), ack);
    const challenge = wire.newChallenge(domain, bin('a1b2c3d4e5f607'));
    assert.equal(hex(challenge), '4c1234a1b2c3d4e5f607982e');
    assert.equal(hex(await wire.newToken(key, domain, subject, { nonce, bucket, challenge })), answer);
  }
});

test('texts match the example in WIRE_FORMAT.md', async () => {
  const [frame] = wire.textFrames('Hi', { nonce: 0xabcd, channel: 1 });
  assert.equal(hex(frame), '50000182abcd48690000000000000000000000000000e06f');
  assert.ok(hex(await wire.textAck(frame)).startsWith('58000163bb29221de55a'));
});

test('texts of every size survive the trip through sound', () => {
  for (const text of ['Hi', 'नमस्ते 🦇', 'x'.repeat(36), 'A long story. '.repeat(20)]) {
    const reader = new wire.TextReader();
    const frames = wire.textFrames(text);
    const read = frames.map((f) => reader.read(through(f)));
    assert.equal(read.at(-1).text, text);
    assert.ok(read.slice(0, -1).every((r) => r.text === null));
    assert.equal(reader.read(through(frames[0])).isNew, false);
  }
});

test('a gate lets a ticket in once, and ignores forgeries', async () => {
  const gate = new wire.Verifier(issuer, domain);
  const key = await wire.deriveKey(issuer, domain, 7);
  const token = await wire.newToken(key, domain, 7);
  const first = await gate.check(through(token));
  assert.equal(first.status, wire.STATUS.VERIFIED);
  assert.equal(await wire.readAck(key, token, through(first.ack)), wire.STATUS.VERIFIED);
  assert.equal((await gate.check(wire.unpack(await wire.newToken(key, domain, 7)))).status, wire.STATUS.ALREADY_USED);
  assert.equal(await gate.check(wire.unpack(await wire.newToken(wire.randomBytes(32), domain, 8))), null);
  const old = await wire.newToken(await wire.deriveKey(issuer, domain, 9), domain, 9, { bucket: Math.floor(Date.now() / 30000) - 5 });
  assert.equal((await gate.check(wire.unpack(old))).status, wire.STATUS.EXPIRED);
});

test('a recording does not answer a new question', async () => {
  const gate = new wire.Verifier(issuer, domain, { singleUse: false });
  const key = await wire.deriveKey(issuer, domain, 7);
  const [one, two] = [wire.newChallenge(domain), wire.newChallenge(domain)];
  const recording = wire.unpack(await wire.newToken(key, domain, 7, { challenge: one }));
  assert.equal((await gate.check(recording, { challenge: one })).status, wire.STATUS.VERIFIED);
  assert.equal(await gate.check(recording, { challenge: two }), null);
});

test('two phones that talk at once drown each other out, but in turns both are heard', () => {
  const a = voice(wire.hello(domain, 1));
  const b = voice(wire.hello(domain, 2));
  // Now and then one of the two still gets through, as with real voices.
  const together = Array.from({ length: 10 }, () => hear([a, b]).length);
  assert.ok(Math.max(...together) <= 1);
  assert.ok(together.filter((count) => count === 0).length >= 5);
  const heard = hear([a, { ...b, at: a.seconds + 0.15 }]).map((x) => wire.subjectOf(x.frame));
  assert.deepEqual(heard, [1, 2]);
});

test('louder and slower tries get through more noise', () => {
  const rate = (n, noise) => {
    const { volume, speed } = attempt(n);
    const sound = voice(wire.textFrames('Hello')[0], speed);
    return Array.from({ length: 10 }, () => hear([{ pcm: sound.pcm, volume }], { noise }).length).filter(Boolean).length;
  };
  assert.equal(rate(1, 0.01), 10);
  assert.ok(rate(3, 0.1) > rate(1, 0.1));
});
