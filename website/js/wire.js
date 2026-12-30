// The SDK's wire format: docs/WIRE_FORMAT.md. Byte for byte what the Android phones send.

/** Frame type: [code, bytes]. */
const TYPES = {
  TOKEN: [1, 24], ACK: [2, 12], CHALLENGE: [3, 12], TEXT: [4, 24], TEXT_LONG: [5, 44],
  TEXT_ACK: [6, 12], CALL: [7, 12], HELLO: [8, 12], TEXT_PART: [9, 44],
};
export const STATUS = { VERIFIED: 1, ALREADY_USED: 2, EXPIRED: 3, DENIED: 4 };
export const MAX_TEXT_BYTES = 280;

const utf8 = new TextEncoder();
const strictUtf8 = new TextDecoder('utf-8', { fatal: true });
export const textBytes = (text) => utf8.encode(text);
export const same = (a, b) => a.length === b.length && a.every((x, i) => x === b[i]);
const join = (...parts) => Uint8Array.from(parts.flatMap((p) => [...p]));
const bigEndian = (value, bytes) => Array.from({ length: bytes }, (_, i) => Math.floor(value / 256 ** (bytes - 1 - i)) % 256);
const number = (bytes) => bytes.reduce((sum, b) => sum * 256 + b, 0);
export const randomBytes = (n) => crypto.getRandomValues(new Uint8Array(n));

/** CRC-16/CCITT-FALSE. */
export function crc16(bytes) {
  let crc = 0xffff;
  for (const byte of bytes) {
    crc ^= byte << 8;
    for (let i = 0; i < 8; i++) crc = (crc & 0x8000 ? (crc << 1) ^ 0x1021 : crc << 1) & 0xffff;
  }
  return crc;
}

function pack(type, domain, body) {
  const [code, size] = TYPES[type];
  const bytes = new Uint8Array(size);
  bytes.set([(1 << 6) | (code << 2), ...bigEndian(domain, 2)]);
  bytes.set(body, 3);
  bytes.set(bigEndian(crc16(bytes.subarray(0, size - 2)), 2), size - 2);
  return bytes;
}

/** Null for anything that is not an undamaged frame. */
export function unpack(bytes) {
  if (bytes.length < 12 || crc16(bytes.subarray(0, -2)) !== number(bytes.subarray(-2)) || bytes[0] >> 6 !== 1) return null;
  const type = Object.keys(TYPES).find((name) => TYPES[name][0] === ((bytes[0] >> 2) & 15));
  if (!type || TYPES[type][1] !== bytes.length) return null;
  return { type, domain: number(bytes.subarray(1, 3)), body: bytes.subarray(3, -2), bytes };
}

// Texts

/** One frame, or up to 8 for a long text. */
export function textFrames(text, { wantsReply = true, nonce = number(randomBytes(2)), channel = 0 } = {}) {
  const bytes = textBytes(text);
  if (!bytes.length || bytes.length > MAX_TEXT_BYTES) throw new RangeError('A text has 1 to 280 bytes');
  const head = (length) => [(wantsReply ? 0x80 : 0) | length, ...bigEndian(nonce, 2)];
  if (bytes.length <= 36) return [pack(bytes.length <= 16 ? 'TEXT' : 'TEXT_LONG', channel, [...head(bytes.length), ...bytes])];
  const count = Math.ceil(bytes.length / 35);
  return Array.from({ length: count }, (_, i) => {
    const piece = bytes.subarray(i * 35, i * 35 + 35);
    return pack('TEXT_PART', channel, [...head(piece.length), (i << 4) | count, ...piece]);
  });
}

/** Puts texts back together, and tells new ones from repeats. */
export class TextReader {
  #seen = new Set();
  #partial = new Map();

  /** Null if [frame] is no text. */
  read(frame) {
    if (!frame?.type.startsWith('TEXT') || frame.type === 'TEXT_ACK') return null;
    const key = String(frame.bytes);
    const { body } = frame;
    const info = { wantsReply: body[0] > 127, number: number(body.subarray(1, 3)), isNew: !this.#seen.has(key), text: null };
    this.#seen.add(key);
    const isPart = frame.type === 'TEXT_PART';
    const piece = body.slice(isPart ? 4 : 3, (isPart ? 4 : 3) + (body[0] & 63));
    if (isPart) [info.part, info.parts] = [(body[3] >> 4) + 1, body[3] & 15];
    if (!info.isNew) return info;
    let whole = [piece];
    if (isPart) {
      const id = `${info.number}/${info.parts}`;
      const pieces = this.#partial.get(id) ?? [];
      pieces[info.part - 1] = piece;
      this.#partial.set(id, pieces);
      if (Object.keys(pieces).length < info.parts) return info;
      this.#partial.delete(id);
      whole = pieces;
    }
    try {
      info.text = strictUtf8.decode(join(...whole));
    } catch { /* damaged text is never shown */ }
    return info;
  }
}

/** The answer that says "this very frame arrived". */
export async function textAck(textFrame) {
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', textFrame));
  return pack('TEXT_ACK', number(textFrame.subarray(1, 3)), digest.subarray(0, 7));
}

// Calling phones one by one. Not signed: they only decide who speaks next.

export const call = (domain, turns, subject = 0) => pack('CALL', domain, [turns, ...bigEndian(subject, 6)]);
export const hello = (domain, subject) => pack('HELLO', domain, [0, ...bigEndian(subject, 6)]);
export const subjectOf = (frame) => number(frame.body.subarray(1, 7));

// Tickets

async function hmac(secret, ...parts) {
  const key = await crypto.subtle.importKey('raw', secret, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return new Uint8Array(await crypto.subtle.sign('HMAC', key, join(...parts)));
}
const bucketNow = () => Math.floor(Date.now() / 30_000);
const tokenMac = async (key, header, bucket, idAndNonce, challenge) => (await hmac(
  key, utf8.encode(challenge ? 'sonic/v1/token-challenge' : 'sonic/v1/token'), challenge ?? [], header, bigEndian(bucket, 8), idAndNonce,
)).subarray(0, 8);

/** The key of one ticket or one room, made from the issuer's key. */
export async function deriveKey(issuerKey, domain, subject, purpose = 'ticket') {
  const material = await crypto.subtle.importKey('raw', issuerKey, 'HKDF', false, ['deriveBits']);
  const info = join(utf8.encode(`sonic/v1/${purpose}`), bigEndian(domain, 2), bigEndian(subject, 6));
  return new Uint8Array(await crypto.subtle.deriveBits({ name: 'HKDF', hash: 'SHA-256', salt: new Uint8Array(32), info }, material, 256));
}

/** A signed ticket for right now. With [challenge], it only answers that one question. */
export async function newToken(key, domain, subject, { challenge, nonce = randomBytes(4), bucket = bucketNow() } = {}) {
  const idAndNonce = join(bigEndian(subject, 6), nonce);
  const header = [(1 << 6) | (TYPES.TOKEN[0] << 2), ...bigEndian(domain, 2)];
  return pack('TOKEN', domain, [bucket % 256, ...idAndNonce, ...(await tokenMac(key, header, bucket, idAndNonce, challenge))]);
}
export const newChallenge = (domain, nonce = randomBytes(7)) => pack('CHALLENGE', domain, nonce);

export async function tokenAck(key, token, status) {
  const head = [(1 << 6) | (TYPES.ACK[0] << 2), token[1], token[2], status];
  const mac = await hmac(key, utf8.encode('sonic/v1/ack'), head, token);
  return pack('ACK', number(token.subarray(1, 3)), [status, ...mac.subarray(0, 6)]);
}

/** The signed decision about [token], or null if [ack] is not a genuine answer to it. */
export async function readAck(key, token, ack) {
  return ack?.type === 'ACK' && same(await tokenAck(key, token, ack.body[0]), ack.bytes) ? ack.body[0] : null;
}

/** Checks tickets, like the SDK's TokenVerifier. */
export class Verifier {
  #used = new Set();

  constructor(issuerKey, domain, { purpose = 'ticket', singleUse = true } = {}) {
    Object.assign(this, { issuerKey, domain, purpose, singleUse });
  }

  /** The decision and a signed answer, or null for a forgery, which gets no answer at all. */
  async check(frame, { challenge, bucket = bucketNow() } = {}) {
    if (frame?.type !== 'TOKEN' || frame.domain !== this.domain) return null;
    const subject = number(frame.body.subarray(1, 7));
    const key = await deriveKey(this.issuerKey, this.domain, subject, this.purpose);
    // The sound carries only the low byte of the time.
    const sent = bucket + ((frame.body[0] - bucket + 128) & 255) - 128;
    const mac = await tokenMac(key, frame.bytes.subarray(0, 3), sent, frame.body.subarray(1, 11), challenge);
    if (!same(mac, frame.body.subarray(11))) return null;
    const id = this.singleUse ? String(subject) : String(frame.body.subarray(1, 11));
    const status = this.#used.has(id) ? STATUS.ALREADY_USED : Math.abs(sent - bucket) > 1 ? STATUS.EXPIRED : STATUS.VERIFIED;
    if (status === STATUS.VERIFIED) this.#used.add(id);
    return { subject, status, ack: await tokenAck(key, frame.bytes, status) };
  }
}
