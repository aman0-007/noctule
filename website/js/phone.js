// Talks to the real Noctule app on a phone nearby, through this device's own speaker and microphone.
import { Decoder } from './modem.js';
import { attempt, voice } from './room.js';
import { audio, play } from './speaker.js';
import { TextReader, same, textAck, textFrames, unpack } from './wire.js';

const TURNAROUND_MS = 200;
const ECHO_MS = 120;
const REPLY_MS = 3_000;
const wait = (ms) => new Promise((done) => setTimeout(done, ms));

const RECORDER = `registerProcessor('recorder', class extends AudioWorkletProcessor {
  parts = []; size = 0;
  process([[samples]]) {
    if (samples) { this.parts.push(samples.slice()); this.size += samples.length; }
    if (this.size >= 2048) {
      const all = new Float32Array(this.size); let at = 0;
      for (const p of this.parts) { all.set(p, at); at += p.length; }
      this.port.postMessage(all, [all.buffer]); this.parts = []; this.size = 0;
    }
    return true;
  }
})`;

export class Phone {
  #decoder;
  #speaking = false;
  onFrame = () => {};
  onSound = () => {};

  /** Opens the microphone. Fails if the browser, the person or the page's frame does not allow it. */
  async open() {
    if (!navigator.mediaDevices?.getUserMedia) throw new DOMException('No microphone here', 'NotFoundError');
    this.stream = await navigator.mediaDevices.getUserMedia({
      audio: { echoCancellation: false, noiseSuppression: false, autoGainControl: false, channelCount: 1 },
    });
    const c = audio();
    const url = URL.createObjectURL(new Blob([RECORDER], { type: 'text/javascript' }));
    await c.audioWorklet.addModule(url);
    URL.revokeObjectURL(url);
    this.source = new MediaStreamAudioSourceNode(c, { mediaStream: this.stream });
    this.recorder = new AudioWorkletNode(c, 'recorder', { numberOfOutputs: 1 });
    this.recorder.port.onmessage = ({ data }) => this.#hear(data);
    this.source.connect(this.recorder).connect(c.destination); // Silent, but keeps the recorder running.
    this.#listenAfresh();
  }

  close() {
    this.stream?.getTracks().forEach((track) => track.stop());
    this.source?.disconnect();
    this.recorder?.disconnect();
    this.#decoder?.close();
    this.#decoder = null;
  }

  #listenAfresh() {
    this.#decoder?.close();
    this.#decoder = new Decoder();
  }

  #hear(samples) {
    if (this.#speaking || !this.#decoder) return;
    this.onSound(samples);
    for (const { bytes, speed } of this.#decoder.decode(samples)) {
      const frame = unpack(bytes);
      if (frame) this.onFrame(frame, speed);
    }
  }

  /** Plays a parcel, with the microphone closed to our own sound. */
  async say(sound, volume) {
    this.#speaking = true;
    await play(sound.pcm, volume);
    await wait(ECHO_MS);
    if (this.stream) this.#listenAfresh();
    this.#speaking = false;
  }

  /**
   * Sends a text like the app does. Without a microphone there is no answer to hear, so it is played
   * twice and nobody is asked to reply. Resolves to 'delivered', 'sent' or 'no reply'.
   */
  async send(text, onTry, signal, tryForMs = 20_000) {
    const canHear = Boolean(this.stream);
    for (const [i, bytes, all] of textFrames(text, { wantsReply: canHear }).map((f, i, all) => [i, f, all])) {
      const expected = await textAck(bytes);
      const started = performance.now();
      let answered = false;
      for (let n = 1; !answered && (canHear ? performance.now() - started < tryForMs : n <= 2); n++) {
        if (signal.aborted) return 'stopped';
        const { volume, speed } = attempt(canHear ? n : n + 1);
        const sound = voice(bytes, speed);
        onTry({ part: i + 1, parts: all.length, n, sound, volume });
        const reply = canHear && new Promise((done) => {
          this.onFrame = (frame) => same(frame.bytes, expected) && done(true);
        });
        await this.say(sound, volume);
        answered = canHear && await Promise.race([reply, wait(REPLY_MS)]);
        if (!canHear) await wait(400);
      }
      this.onFrame = () => {};
      if (canHear && !answered) return 'no reply';
    }
    return canHear ? 'delivered' : 'sent';
  }

  /** Hears texts from phones and answers them. Calls [onText] with what TextReader reads. */
  listen(onText) {
    const reader = new TextReader();
    this.onFrame = async (frame, speed) => {
      const read = reader.read(frame);
      if (!read) return;
      onText(read, frame);
      if (!read.wantsReply) return;
      const heardAt = performance.now();
      const sound = voice(await textAck(frame.bytes), speed);
      await wait(TURNAROUND_MS - (performance.now() - heardAt));
      await this.say(sound, 1);
    };
  }
}
