// Lets people hear the sounds. The real ones are too high for most ears, so every note is moved down,
// like the detectors that bat watchers use.
import { RATE } from './modem.js';

const SHIFT_HZ = 14_200;
const LOUDNESS = 0.25;
let context;

/** Browsers allow sound only after a tap or a key, so call this from one. */
export function audio() {
  context ??= new AudioContext({ sampleRate: RATE });
  if (context.state === 'suspended') context.resume().catch(() => {});
  return context;
}

/** Plays samples and resolves when they are over. */
export function play(pcm, volume = 1) {
  const c = audio();
  const source = new AudioBufferSourceNode(c, { buffer: new AudioBuffer({ length: pcm.length, sampleRate: RATE }) });
  source.buffer.copyToChannel(pcm, 0);
  const mixer = new GainNode(c, { gain: 0 });
  const shift = new OscillatorNode(c, { frequency: SHIFT_HZ });
  shift.connect(mixer.gain);
  source.connect(mixer)
    .connect(new BiquadFilterNode(c, { type: 'lowpass', frequency: 5_800 }))
    .connect(new GainNode(c, { gain: volume * LOUDNESS }))
    .connect(c.destination);
  shift.start();
  source.start();
  return new Promise((done) => {
    source.onended = () => {
      shift.stop();
      done();
    };
  });
}

/** The switch at the top of the page. */
export const speaker = {
  on: false,
  play(pcm, volume) {
    if (this.on) play(pcm, volume);
  },
};
