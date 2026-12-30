// Plays the real sounds. Most people cannot hear them, so there is also a "bat detector" mode, which
// moves every note down into the range of human ears, like the detectors that bat watchers use.
import { RATE } from './modem.js';

const SHIFT_HZ = 14_200;
let context;

/** Browsers allow sound only after a tap or a key, so call this from one. */
export function audio() {
  context ??= new AudioContext({ sampleRate: RATE, latencyHint: 'interactive' });
  if (context.state === 'suspended') context.resume().catch(() => {});
  return context;
}

/** Plays samples and resolves when they have left the speaker. */
export function play(pcm, volume = 1, { forEars = false } = {}) {
  const c = audio();
  const source = new AudioBufferSourceNode(c, { buffer: new AudioBuffer({ length: pcm.length, sampleRate: RATE }) });
  source.buffer.copyToChannel(pcm, 0);
  const out = new GainNode(c, { gain: volume });
  out.connect(c.destination);
  let shift;
  if (forEars) {
    const mixer = new GainNode(c, { gain: 0 });
    shift = new OscillatorNode(c, { frequency: SHIFT_HZ });
    shift.connect(mixer.gain);
    shift.start();
    out.gain.value = volume * 0.25;
    source.connect(mixer).connect(new BiquadFilterNode(c, { type: 'lowpass', frequency: 5_800 })).connect(out);
  } else source.connect(out);
  source.start();
  return new Promise((done) => {
    source.onended = () => {
      shift?.stop();
      setTimeout(done, (c.outputLatency || 0.05) * 1000);
    };
  });
}

/** What the pictures on this page sound like: 'off', 'ears' or 'real'. */
export const speaker = {
  mode: 'off',
  play(pcm, volume) {
    if (this.mode !== 'off') play(pcm, volume, { forEars: this.mode === 'ears' });
  },
};
