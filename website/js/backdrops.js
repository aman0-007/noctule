// The scenery. Flat shapes in the app's colours; [g] is the height of the ground.
import { INK } from './look.js';

const box = (c, x, y, w, h, r, color) => {
  c.fillStyle = color;
  c.beginPath();
  c.roundRect(x, y, w, h, r);
  c.fill();
};
const disc = (c, x, y, r, color) => {
  c.fillStyle = color;
  c.beginPath();
  c.arc(x, y, r, 0, 7);
  c.fill();
};
const shape = (c, color, ...points) => {
  c.fillStyle = color;
  c.beginPath();
  for (const [x, y] of points) c.lineTo(x, y);
  c.fill();
};
const words = (c, text, x, y, size, color) => {
  c.fillStyle = color;
  c.font = `800 ${size}px "Baloo 2", sans-serif`;
  c.textAlign = 'center';
  c.fillText(text, x, y);
};
function hills(c, w, g, color, height, shift) {
  c.fillStyle = color;
  c.beginPath();
  c.moveTo(0, g + 40);
  for (let x = 0; x <= w + 12; x += 12) c.lineTo(x, g - height * (0.6 + 0.4 * Math.sin(x / 130 + shift)));
  c.lineTo(w + 12, g + 40);
  c.fill();
}

export const dusk = (c, w, g, t) => {
  disc(c, w * 0.5, g * 0.34, Math.min(w, g) * 0.2, '#ffd8a0');
  disc(c, w * 0.5 + 10, g * 0.34 - 8, Math.min(w, g) * 0.155, '#ffe7bd');
  hills(c, w, g, '#f49a62', g * 0.3, 0.8);
  hills(c, w, g, '#d9774f', g * 0.16, 3);
  for (let i = 0; i < 5; i++) {
    const x = (((i * 0.23 + t * 0.012) % 1.2) - 0.1) * w;
    const y = g * (0.14 + 0.07 * (i % 3));
    c.strokeStyle = INK.night;
    c.lineWidth = 2.5;
    c.beginPath();
    const f = Math.sin(t * 8 + i) * 4;
    c.moveTo(x - 9, y - f);
    c.quadraticCurveTo(x - 4, y - 5, x, y);
    c.quadraticCurveTo(x + 4, y - 5, x + 9, y - f);
    c.stroke();
  }
};

export const bus = (c, w, g, t) => {
  hills(c, w, g, '#f7c94c', g * 0.4, 1);
  const [bw, bh] = [Math.min(w * 0.62, 520), Math.min(g * 0.62, 250)];
  const [x, y] = [w - bw * 0.93, g - bh - 12 + Math.sin(t * 20) * 0.6];
  box(c, x, y, bw, bh, 26, INK.ember);
  box(c, x, y + bh * 0.62, bw, bh * 0.1, 0, INK.moon);
  box(c, x + bw * 0.05, y - bh * 0.04, bw * 0.3, bh * 0.16, 8, INK.night);
  words(c, '7  City', x + bw * 0.2, y + bh * 0.075, Math.min(bh * 0.1, bw * 0.06), INK.butter);
  for (let i = 0; i < 2; i++) box(c, x + bw * (0.06 + i * 0.19), y + bh * 0.18, bw * 0.16, bh * 0.32, 10, '#ffe3c4');
  box(c, x + bw * 0.46, y + bh * 0.16, bw * 0.3, bh * 0.84, 12, '#8f3219');
  for (let i = 0; i < 2; i++) {
    const at = x + bw * (0.2 + i * 0.68);
    disc(c, at, g - 6, bh * 0.15, INK.night);
    disc(c, at, g - 6, bh * 0.07, INK.lilac);
  }
};

export const fair = (c, w, g, t) => {
  const r = Math.min(g * 0.34, w * 0.2);
  const [x, y] = [w * 0.24, g - r * 1.22];
  c.strokeStyle = '#8c74cf';
  c.lineWidth = 5;
  c.beginPath();
  c.arc(x, y, r, 0, 7);
  for (let i = 0; i < 8; i++) {
    const a = t * 0.1 + (i * Math.PI) / 4;
    c.moveTo(x, y);
    c.lineTo(x + Math.cos(a) * r, y + Math.sin(a) * r);
  }
  c.moveTo(x - r * 0.6, g + 10);
  c.lineTo(x, y);
  c.lineTo(x + r * 0.6, g + 10);
  c.stroke();
  for (let i = 0; i < 8; i++) {
    const a = t * 0.1 + (i * Math.PI) / 4;
    disc(c, x + Math.cos(a) * r, y + Math.sin(a) * r + 6, r * 0.12, [INK.ember, INK.butter, INK.teal, INK.rose][i % 4]);
  }
  const gw = Math.min(150, w * 0.2);
  const gate = Math.min(w * 0.86, w - gw * 0.72);
  const top = g - Math.min(g * 0.7, 260);
  for (const side of [-1, 1]) box(c, gate + side * gw * 0.5 - 9, top, 18, g - top + 20, 6, INK.violet);
  box(c, gate - gw * 0.68, top - 22, gw * 1.36, 48, 14, INK.violet);
  words(c, 'Gate', gate, top + 12, Math.min(28, gw * 0.28), INK.butter);
  for (let i = 0; i <= 14; i++) {
    const s = i / 14;
    disc(c, s * (gate - gw * 0.6), g * 0.1 + Math.sin(s * Math.PI * 3) ** 2 * 26, 5, Math.sin(t * 4 + i) > 0 ? INK.butter : INK.moon);
  }
};

export const classroom = (c, w, g) => {
  box(c, 0, 0, w, g + 40, 0, '#b9e8ca');
  const bw = Math.min(w * 0.56, 480);
  box(c, w * 0.5 - bw / 2 - 8, g * 0.05 - 8, bw + 16, g * 0.3 + 16, 14, '#b4764a');
  box(c, w * 0.5 - bw / 2, g * 0.05, bw, g * 0.3, 8, '#256b58');
  words(c, 'Bats use echoes', w * 0.5, g * 0.24, Math.min(34, w * 0.055), INK.moon);
  box(c, 0, g * 0.78, w, g * 0.3, 0, '#8fd0a6');
};

export const museum = (rooms) => (c, w, g) => {
  rooms.forEach(({ color, draw }, i) => {
    const x = (i * w) / rooms.length;
    const rw = w / rooms.length;
    box(c, x, 0, rw + 1, g + 40, 0, color);
    const s = Math.min(rw * 0.6, g * 0.3);
    box(c, x + rw / 2 - s / 2 - 8, g * 0.1 - 8, s + 16, s + 16, 6, INK.butter);
    box(c, x + rw / 2 - s / 2, g * 0.1, s, s, 2, INK.moon);
    draw(c, x + rw / 2, g * 0.1 + s / 2, s / 100);
    if (i) box(c, x - 6, 0, 12, g + 40, 0, INK.night);
  });
};
export const PICTURES = {
  fossil(c, x, y, s) {
    c.strokeStyle = '#a8502f';
    c.lineWidth = 6 * s;
    c.beginPath();
    for (let a = 0; a < 17; a += 0.2) c.lineTo(x + Math.cos(a) * a * 2.1 * s, y + Math.sin(a) * a * 2.1 * s);
    c.stroke();
  },
  planet(c, x, y, s) {
    disc(c, x, y, 24 * s, INK.violet);
    c.strokeStyle = INK.ember;
    c.lineWidth = 5 * s;
    c.beginPath();
    c.ellipse(x, y, 42 * s, 12 * s, -0.4, 0, 7);
    c.stroke();
  },
  boat(c, x, y, s) {
    shape(c, INK.teal, [x - 34 * s, y + 14 * s], [x + 34 * s, y + 14 * s], [x + 20 * s, y + 32 * s], [x - 20 * s, y + 32 * s]);
    shape(c, INK.ember, [x - 2 * s, y - 34 * s], [x - 2 * s, y + 8 * s], [x - 28 * s, y + 8 * s]);
    shape(c, INK.rose, [x + 4 * s, y - 24 * s], [x + 4 * s, y + 8 * s], [x + 24 * s, y + 8 * s]);
  },
};

export const vault = (c, w, g) => {
  box(c, 0, 0, w, g + 40, 0, INK.sky);
  for (let i = 0; i < Math.ceil(w / 90); i++) box(c, i * 90 + 8, g * 0.08, 74, g, 12, i % 2 ? '#7fc4e6' : '#86c9ea');
  const x = w * 0.82;
  const r = Math.min(g * 0.36, w * 0.2, 130);
  disc(c, x, g - r * 0.9, r * 1.1, '#3f7f9c');
  disc(c, x, g - r * 0.9, r * 0.9, INK.night);
  c.strokeStyle = INK.butter;
  c.lineWidth = 6;
  c.setLineDash([4, 16]);
  c.lineCap = 'round';
  c.beginPath();
  c.arc(x, g - r * 0.9, r, 0, 7);
  c.stroke();
  c.setLineDash([]);
};

export const mountains = (c, w, g, t) => {
  for (let i = 0; i < 26; i++) {
    c.globalAlpha = 0.5 + 0.5 * Math.sin(t * 2 + i * 3);
    disc(c, ((i * 137) % 100) / 100 * w, ((i * 61) % 100) / 100 * g * 0.5, 1.8, INK.moon);
  }
  c.globalAlpha = 1;
  disc(c, w * 0.16, g * 0.2, 34, INK.moon);
  disc(c, w * 0.16 + 14, g * 0.2 - 8, 29, '#4a4f8f');
  shape(c, '#6a70b8', [0, g + 40], [0, g * 0.62], [w * 0.2, g * 0.34], [w * 0.42, g * 0.7], [w * 0.62, g * 0.24], [w, g * 0.72], [w, g + 40]);
  shape(c, INK.moon, [w * 0.62, g * 0.24], [w * 0.565, g * 0.37], [w * 0.61, g * 0.35], [w * 0.65, g * 0.39], [w * 0.7, g * 0.348]);
  shape(c, '#555ba3', [0, g + 40], [0, g * 0.8], [w * 0.3, g * 0.56], [w * 0.55, g * 0.84], [w * 0.8, g * 0.6], [w, g * 0.85], [w, g + 40]);
  const x = w * 0.9;
  const s = Math.min(w * 0.16, 110);
  shape(c, INK.butter, [x - s, g + 10], [x, g - s * 1.15], [x + s, g + 10]);
  shape(c, '#b98a1e', [x - s * 0.3, g + 10], [x, g - s * 0.75], [x + s * 0.3, g + 10]);
};

export const station = (c, w, g, t) => {
  box(c, 0, g * 0.1, w, g * 0.09, 0, '#d9605a');
  for (let i = 0; i < 5; i++) box(c, w * (0.1 + i * 0.2) - 5, g * 0.18, 10, g, 0, '#d9605a');
  const x = w * 0.5;
  box(c, x - 90, g * 0.24, 180, 46, 10, INK.night);
  words(c, 'Platform 4', x, g * 0.24 + 32, 24, INK.butter);
  const ride = ((t * 0.06) % 1.8) - 0.5;
  const y = g * 0.52;
  box(c, ride * w, y, w * 0.46, g * 0.3, 20, INK.teal);
  for (let i = 0; i < 4; i++) box(c, ride * w + w * (0.03 + i * 0.105), y + g * 0.05, w * 0.08, g * 0.11, 8, INK.moon);
  box(c, 0, g * 0.82, w, 8, 0, '#a8413c');
};

export const workshop = (state) => (c, w, g, t) => {
  hills(c, w, g, '#8fd4a8', g * 0.36, 2);
  const shaky = state.noise * 160;
  for (let i = 0; i < 46; i++) {
    if (i / 46 > state.noise * 7) break;
    const x = ((i * 53) % 100) / 100 * w + Math.sin(t * 40 + i) * shaky * 0.2;
    const y = ((i * 31) % 100) / 100 * g * 0.86;
    c.strokeStyle = i % 2 ? INK.moon : '#6fb98a';
    c.lineWidth = 3;
    c.beginPath();
    for (let k = 0; k < 5; k++) c.lineTo(x + k * 7, y + (k % 2 ? 8 : 0) * (0.5 + Math.random()));
    c.stroke();
  }
  c.globalAlpha = Math.min(1, state.echo * 2);
  for (const side of [0, 1]) for (let i = 0; i < 9; i++) {
    box(c, side ? w - 34 + (i % 2) * 8 : (i % 2) * -8, i * (g / 8), 34, g / 8 - 5, 4, '#5c9d76');
  }
  c.globalAlpha = 1;
};

export const phones = (c, w, g) => {
  const pw = Math.min(w * 0.4, 230);
  const ph = Math.min(g * 0.9, pw * 1.75);
  for (const [x, screen] of [[w * 0.25, INK.apricot], [w * 0.75, INK.sky]]) {
    const y = g - ph;
    box(c, x - pw / 2, y, pw, ph, 28, INK.night);
    box(c, x - pw / 2 + 9, y + 9, pw - 18, ph - 18, 20, screen);
    box(c, x - 22, y + 18, 44, 9, 5, INK.night);
    box(c, x - pw / 2 + 9, g - 9 - ph * 0.12, pw - 18, ph * 0.12, 0, INK.night);
  }
};
