// What bats do on a stage. Each step really happens: a sound is made, sent through a simulated room, and decoded.
import { attempt, hear, voice } from './room.js';
import { speaker } from './speaker.js';
import { TextReader, same, textAck, textFrames, unpack } from './wire.js';

const STOPPED = Symbol('stopped');

/** One thing at a time on a stage. Starting the next one ends the last. */
export class Act {
  #run = 0;
  busy = false;

  constructor(stage, status, onBusy = () => {}) {
    Object.assign(this, { stage, status, onBusy });
  }

  async start(story) {
    const run = ++this.#run;
    const alive = () => {
      if (run !== this.#run) throw STOPPED;
    };
    this.stage.clear();
    for (const bat of this.stage.bats) bat.mood = 'calm';
    this.#setBusy(true);
    try {
      await story(new Scene(this, alive));
    } catch (e) {
      if (e !== STOPPED) throw e;
    } finally {
      if (run === this.#run) this.#setBusy(false);
    }
  }

  stop() {
    this.#run++;
    this.stage.clear();
    this.#setBusy(false);
  }

  #setBusy(busy) {
    this.busy = busy;
    this.onBusy(busy);
  }
}

class Scene {
  constructor(act, alive) {
    Object.assign(this, { stage: act.stage, act, alive });
  }

  tell(text) {
    this.alive();
    this.act.status.textContent = text;
  }

  say(bat, text, tone) {
    this.alive();
    this.stage.say(bat, text, tone);
  }

  async wait(ms) {
    await new Promise((done) => setTimeout(done, ms));
    this.alive();
  }

  /**
   * [from] plays [bytes], and the result is what [to] hears. The [n]th try is louder, or slower.
   * [fast] shortens the picture, not the sound that is decoded. [lost] sounds reach nobody.
   */
  async sound(from, to, bytes, { n = 2, speed, room, fast = 1, lost = false, keepMood = false } = {}) {
    this.alive();
    const plan = attempt(n);
    const sound = voice(bytes, speed ?? plan.speed);
    if (!keepMood) from.mood = 'shout';
    for (const bat of to) if (bat.mood !== 'sad') bat.mood = 'listen';
    if (fast < 2) speaker.play(sound.pcm, plan.volume);
    await this.stage.fly(from, to, sound.notes, (sound.seconds * 1000) / fast, { strength: plan.volume });
    this.alive();
    if (!keepMood) from.mood = 'listen';
    return { sound, heard: lost ? null : hear([{ pcm: sound.pcm, volume: plan.volume }], room)[0] ?? null };
  }

  /**
   * Sends a text the way the SDK does: again and again until it is answered, louder and then slower.
   * [lose] decides which sounds never arrive. Resolves to true if everything arrived and was answered.
   */
  async text(from, to, text, { room, tries = 6, lose = () => false, onTry = () => {}, onPart = () => {}, onTold = () => {} } = {}) {
    const frames = textFrames(text);
    const reader = new TextReader();
    for (const [i, bytes] of frames.entries()) {
      const expected = await textAck(bytes);
      let answered = false;
      for (let n = 1; n <= tries && !answered; n++) {
        onTry({ part: i + 1, parts: frames.length, n, ...attempt(n) });
        const { heard } = await this.sound(from, [to], bytes, { n, room, lost: lose(i, n) });
        const read = heard && reader.read(heard.frame);
        onPart({ part: i + 1, parts: frames.length, n, arrived: Boolean(read) });
        if (!read) {
          to.mood = 'calm';
          await this.wait(700);
          continue;
        }
        if (read.text !== null) onTold(read.text);
        await this.wait(200);
        const reply = await this.sound(to, [from], expected, { n: Math.max(2, n), speed: heard.speed, room });
        answered = Boolean(reply.heard) && same(reply.heard.frame.bytes, unpack(expected).bytes);
        await this.wait(answered ? 150 : 500);
      }
      if (!answered) return false;
    }
    return true;
  }
}
