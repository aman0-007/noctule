// A simulated room: real sounds, mixed with noise, echoes and each other, then really decoded.
import { Decoder, RATE, SPEED, encode, notesOf } from './modem.js';
import { unpack } from './wire.js';

/** How much of the sound is left when it reaches the other phone. */
const REACH = 0.1;

/**
 * What a phone hears when [sounds] arrive together: {pcm, volume = 1, at = 0 seconds}.
 * [noise] is the loudness of the room's hiss, [echo] from 0 to 1 how much the walls throw back.
 */
export function hear(sounds, { noise = 0.001, echo = 0 } = {}) {
  const pad = RATE / 10;
  const length = Math.max(...sounds.map((s) => Math.round((s.at ?? 0) * RATE) + s.pcm.length)) + RATE / 2 + pad;
  const air = new Float32Array(length);
  for (const { pcm, volume = 1, at = 0 } of sounds) {
    const from = pad + Math.round(at * RATE);
    for (let i = 0; i < pcm.length; i++) air[from + i] += pcm[i] * volume * REACH;
  }
  if (echo > 0) for (const [ms, share] of [[23, 0.7], [41, 0.6], [67, 0.5], [97, 0.4], [139, 0.3]]) {
    const late = Math.round((ms * RATE) / 1000);
    for (let i = length - 1; i >= late; i--) air[i] += air[i - late] * share * echo;
  }
  for (let i = 0; i < length; i++) air[i] += (Math.random() + Math.random() + Math.random() - 1.5) * 2 * noise;
  const decoder = new Decoder();
  try {
    return decoder.decode(air).map(({ bytes, speed }) => ({ frame: unpack(bytes), speed })).filter((x) => x.frame);
  } finally {
    decoder.close();
  }
}

/** A parcel as sound, ready to play and to draw. */
export function voice(bytes, speed = SPEED.NORMAL) {
  const pcm = encode(bytes, speed);
  return { bytes, speed, pcm, notes: notesOf(pcm, speed), seconds: pcm.length / RATE };
}

/** How the SDK repeats: louder each time, and from the third try every other one is slower and clearer. */
export const attempt = (n) => ({
  volume: [0.5, 0.8][n - 1] ?? 1,
  speed: n > 2 && n % 2 === 1 ? SPEED.SLOW : SPEED.NORMAL,
});
