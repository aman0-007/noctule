// The SDK's own C++ modem, compiled for the browser. Bytes become notes between 15 and 19.5 kHz, and back.
import load from './modem.wasm.js';

export const RATE = 48_000;
export const SPEED = { SLOW: 0, NORMAL: 1 };
const ROWS = 48;
const FRAME = 1024;
const lib = await load();

const withBytes = (size, use) => {
  const at = lib._malloc(size);
  try {
    return use(at);
  } finally {
    lib._free(at);
  }
};

/** The sound for [bytes], as samples from -1 to 1. */
export const encode = (bytes, speed = SPEED.NORMAL) => withBytes(bytes.length, (at) => {
  lib.HEAPU8.set(bytes, at);
  const count = lib._encode(speed, at, bytes.length);
  const from = lib._pcm() >> 2;
  return lib.HEAPF32.slice(from, from + count);
});

/** Listens to a stream of samples. Close it after use. */
export class Decoder {
  #handle = lib._openDecoder();

  /** The parcels completed by [samples]. */
  decode(samples) {
    return withBytes(samples.length * 4, (at) => {
      lib.HEAPF32.set(samples, at >> 2);
      const size = lib._decode(this.#handle, at, samples.length);
      const from = lib._records();
      const records = lib.HEAPU8.slice(from, from + size);
      const found = [];
      for (let i = 0; i < size; i += 2 + records[i + 1]) {
        found.push({ speed: records[i], bytes: records.slice(i + 2, i + 2 + records[i + 1]) });
      }
      return found;
    });
  }

  close() {
    lib._closeDecoder(this.#handle);
  }
}

const waves = Array.from({ length: ROWS * 2 }, (_, note) => 2 * Math.cos((2 * Math.PI * (15_000 + note * 46.875)) / RATE));

/** The notes in a sound: one array for each chord, with the strength of 48 pitches from 0 to 1. */
export function notesOf(pcm, speed = SPEED.NORMAL) {
  const column = (speed === SPEED.SLOW ? 9 : 6) * FRAME;
  return Array.from({ length: Math.floor(pcm.length / column) }, (_, i) => {
    const rows = new Float32Array(ROWS);
    const from = i * column + 2 * FRAME;
    waves.forEach((k, note) => {
      let a = 0;
      let b = 0;
      for (let n = from; n < from + FRAME; n++) [a, b] = [pcm[n] + k * a - b, a];
      const row = note >> 1;
      rows[row] = Math.max(rows[row], a * a + b * b - k * a * b);
    });
    const top = Math.max(...rows) || 1;
    return rows.map((x) => x / top);
  });
}
