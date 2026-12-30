// A little theatre: bats on a hill, their speech bubbles, and the sounds that fly between them.
import { INK, drawBat, noteColor } from './look.js';

export const calm = matchMedia('(prefers-reduced-motion: reduce)');
const pointer = { x: innerWidth / 2, y: innerHeight / 2 };
addEventListener('pointermove', (e) => Object.assign(pointer, { x: e.clientX, y: e.clientY }), { passive: true });

const stages = new Set();
const seen = new IntersectionObserver((entries) => {
  for (const e of entries) e.target.stage.visible = e.isIntersecting;
});
function frame(now) {
  for (const stage of stages) if (stage.visible) stage.draw(calm.matches ? 1 : now / 1000);
  requestAnimationFrame(frame);
}
requestAnimationFrame(frame);

export class Stage {
  bats = [];
  #flights = [];
  #size = [0, 0];

  /**
   * [backdrop] paints the scenery: (context, width, ground, time). The ground is where bats stand, at
   * [hill] pixels from the bottom.
   */
  constructor(box, { backdrop = () => {}, hill = 34 } = {}) {
    Object.assign(this, { box, backdrop, hill, visible: true });
    this.canvas = document.createElement('canvas');
    this.canvas.setAttribute('aria-hidden', 'true');
    this.context = this.canvas.getContext('2d');
    box.append(this.canvas);
    box.stage = this;
    seen.observe(box);
    this.resizing = new ResizeObserver(() => this.#resize());
    this.resizing.observe(box);
    stages.add(this);
    this.canvas.addEventListener('pointerdown', (e) => this.#poke(e));
  }

  close() {
    stages.delete(this);
    seen.unobserve(this.box);
    this.resizing.disconnect();
    this.box.replaceChildren();
  }

  /**
   * Adds a bat at [x], from 0 to 1 across. [size] is its width as a share of the stage, up to [max]
   * pixels, and [lift] how high above the hill it is.
   */
  add({ x, size = 0.3, max = 190, lift = 0, name, ...bat }) {
    const label = document.createElement('div');
    label.className = 'bubble';
    label.hidden = true;
    this.box.append(label);
    const added = { mood: 'calm', seed: this.bats.length * 1.7, ...bat, x, size, max, lift, label, name };
    this.bats.push(added);
    this.#place(added);
    return added;
  }

  remove(bat) {
    bat.label.remove();
    this.bats = this.bats.filter((other) => other !== bat);
  }

  /** What [bat] says. Null for silence. [tone] is 'good', 'bad' or 'think'. */
  say(bat, text, tone = '') {
    bat.label.hidden = text == null;
    bat.label.textContent = text ?? '';
    bat.label.className = `bubble ${tone}`;
    this.#place(bat);
  }

  /** Lets the [notes] of a sound fly from one bat to others for [ms]. */
  fly(from, to, notes, ms, { strength = 1 } = {}) {
    const flight = { from, to, notes, ms, strength, start: performance.now() };
    this.#flights.push(flight);
    return new Promise((done) => setTimeout(() => {
      this.#flights = this.#flights.filter((other) => other !== flight);
      done();
    }, ms));
  }

  clear() {
    this.#flights = [];
    for (const bat of this.bats) this.say(bat, null);
  }

  widthOf(bat) {
    return Math.min(bat.max, this.#size[0] * bat.size);
  }

  at(bat) {
    const [w, h] = this.#size;
    return [bat.x * w, h - this.hill - bat.lift * (h - this.hill)];
  }

  #resize() {
    const { clientWidth: w, clientHeight: h } = this.box;
    const scale = Math.min(devicePixelRatio, 2);
    this.#size = [w, h];
    this.canvas.width = w * scale;
    this.canvas.height = h * scale;
    this.context.setTransform(scale, 0, 0, scale, 0, 0);
    for (const bat of this.bats) this.#place(bat);
  }

  /** Bubbles sit above the ears, and stay inside the stage. */
  #place(bat) {
    const [w, h] = this.#size;
    if (bat.label.hidden || !w) return;
    const [x, y] = this.at(bat);
    const half = bat.label.offsetWidth / 2;
    const left = Math.max(half + 8, Math.min(w - half - 8, x));
    bat.label.style.left = `${left}px`;
    bat.label.style.bottom = `${h - y + this.widthOf(bat) * 0.58 + 10}px`;
    bat.label.style.setProperty('--tail', `${x - left}px`);
  }

  #poke(e) {
    const box = this.canvas.getBoundingClientRect();
    const [px, py] = [e.clientX - box.left, e.clientY - box.top];
    const hit = this.bats.findLast((bat) => {
      const [x, y] = this.at(bat);
      const w = this.widthOf(bat);
      return Math.abs(px - x) < w * 0.35 && py < y + 6 && py > y - w * 0.6;
    });
    if (!hit) return;
    if (this.onPoke?.(hit)) return;
    const before = hit.mood;
    hit.mood = 'happy';
    setTimeout(() => hit.mood === 'happy' && (hit.mood = before), 900);
  }

  draw(time) {
    const c = this.context;
    const [w, h] = this.#size;
    if (!w) return;
    const ground = h - this.hill;
    c.clearRect(0, 0, w, h);
    this.backdrop(c, w, ground, time);
    for (const flight of this.#flights) this.#rings(c, flight);
    c.fillStyle = INK.night;
    c.beginPath();
    c.moveTo(0, h);
    c.lineTo(0, ground + 14);
    c.quadraticCurveTo(w / 2, ground - 24, w, ground + 14);
    c.lineTo(w, h);
    c.fill();
    const box = this.canvas.getBoundingClientRect();
    for (const bat of this.bats) {
      const [x, y] = this.at(bat);
      const away = [pointer.x - box.left - x, pointer.y - box.top - y + 40];
      const far = Math.hypot(...away) || 1;
      c.save();
      c.translate(x, y);
      c.globalAlpha = bat.faded ? 0.35 : 1;
      drawBat(c, bat, time, this.widthOf(bat), away.map((d) => (d / far) * Math.min(1, far / 160)));
      c.restore();
    }
    for (const flight of this.#flights) for (const to of flight.to) this.#notes(c, flight, to);
  }

  #mouth(bat) {
    const [x, y] = this.at(bat);
    return [x, y - this.widthOf(bat) * 0.17];
  }

  #rings(c, { from, start, strength }) {
    const [x, y] = this.#mouth(from);
    const age = (performance.now() - start) / 1000;
    c.strokeStyle = INK.moon;
    c.lineWidth = 5;
    for (let i = 0; i < 4; i++) {
      const phase = (age * 0.8 + i / 4) % 1;
      if (age * 0.8 + i / 4 < 1) continue;
      c.globalAlpha = (1 - phase) * 0.8;
      c.beginPath();
      c.arc(x, y, (0.15 + phase * 0.85) * Math.max(120, this.#size[0] * 0.4) * (0.6 + strength * 0.4), 0, 7);
      c.stroke();
    }
    c.globalAlpha = 1;
  }

  /** Every column is a chord of the real sound, on its way through the air. */
  #notes(c, { from, notes, ms, start, strength }, to) {
    const [x1, y1] = this.#mouth(from);
    const [x2, y2] = this.#mouth(to);
    const travel = Math.min(700, ms * 0.45);
    const age = performance.now() - start;
    const height = Math.min(90, this.#size[1] * 0.2) * (0.55 + 0.45 * strength);
    notes.forEach((chord, i) => {
      const way = (age - (i / notes.length) * (ms - travel)) / travel;
      if (way <= 0 || way >= 1) return;
      const arc = Math.sin(way * Math.PI);
      const x = x1 + (x2 - x1) * way;
      const y = y1 + (y2 - y1) * way - arc * Math.min(70, this.#size[1] * 0.14);
      c.globalAlpha = Math.min(1, arc * 2.4) * (0.45 + 0.55 * strength);
      chord.forEach((power, row) => {
        if (power < 0.35) return;
        c.fillStyle = noteColor(row);
        c.beginPath();
        c.arc(x, y - (row / 48 - 0.5) * height * (0.3 + arc * 0.7), 2 + power * 2.6, 0, 7);
        c.fill();
      });
    });
    c.globalAlpha = 1;
  }
}
