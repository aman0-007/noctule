// Colours and bats, drawn like in the Noctule app.

export const INK = {
  night: '#1e2147', nightSoft: '#343868', moon: '#fff6e3', apricot: '#ffb26b', butter: '#ffd65c', rose: '#ff9c94',
  sky: '#93d3f2', mint: '#98dfb2', lilac: '#cdbbf8', ember: '#e4572e', teal: '#13808a', pink: '#ffc9a8', violet: '#6b4fc8',
};
/** Eep talks, Eeko listens, and the rest of the colony helps out. */
export const COATS = { eep: INK.ember, eeko: INK.teal, plum: '#7a4fb5', moss: '#4f8a4b', rust: '#a8502f', slate: '#4b5fa8' };

const mix = (a, b, share) => {
  const at = (hex, i) => parseInt(hex.slice(1 + i * 2, 3 + i * 2), 16);
  return `rgb(${[0, 1, 2].map((i) => Math.round(at(a, i) + (at(b, i) - at(a, i)) * share)).join()})`;
};
const path = (d) => new Path2D(d);
const WING = path('M70 48C48 26 24 26 6 38Q16 48 14 64Q26 58 34 70Q46 64 52 78Q60 74 72 82Z');
const EAR = path('M74 44C58 32 56 12 60-4C78 0 92 12 97 32Z');
const INNER = path('M76 34C67 26 65 14 66 5C76 9 84 17 87 27Z');
const BODY = path('M100 22C126 22 138 42 138 64C138 90 122 103 100 103C78 103 62 90 62 64C62 42 74 22 100 22Z');

/**
 * One bat on a 200 by 120 sheet, standing at (0, 0) and [width] wide. [bat] has a mood ('calm', 'busy',
 * 'shout', 'listen', 'happy', 'sad', 'sleep' or 'fly') and a coat; [gaze] is where it looks, each from -1 to 1.
 */
export function drawBat(c, bat, time, width, gaze = [0, 0]) {
  const { mood = 'calm', coat = COATS.eep } = bat;
  const t = time + (bat.seed ?? 0);
  bat.ears = (bat.ears ?? 1) + ((mood === 'listen' ? 1.35 : mood === 'sad' || mood === 'sleep' ? 0.8 : 1) - (bat.ears ?? 1)) * 0.18;
  const lively = mood === 'happy' || mood === 'shout' || mood === 'fly';
  const flap = Math.sin(t * (lively ? 14 : 2.4)) * { happy: 16, shout: 7, fly: 26 }[mood] || Math.sin(t * 2.4) * 3;
  const hop = mood === 'happy' ? -Math.abs(Math.sin(t * 7)) * 8 : Math.sin(t * 2.4) * 1.2;
  const shade = (bat.shade ??= {})[coat] ??= mix(coat, INK.night, 0.28);
  const mirror = (draw) => {
    draw();
    c.save();
    c.translate(200, 0);
    c.scale(-1, 1);
    draw();
    c.restore();
  };
  const turn = (degrees, x, y) => {
    c.translate(x, y);
    c.rotate((degrees * Math.PI) / 180);
    c.translate(-x, -y);
  };
  const fill = (shape, color) => {
    c.fillStyle = color;
    c.fill(shape);
  };
  const oval = (x, y, rx, ry, color) => {
    c.fillStyle = color;
    c.beginPath();
    c.ellipse(x, y, rx, ry, 0, 0, 7);
    c.fill();
  };
  c.save();
  c.scale(width / 200, width / 200);
  c.translate(-100 + (mood === 'shout' ? Math.sin(t * 60) * 1.2 : 0), -108 + hop);
  mirror(() => {
    c.save();
    turn(-flap, 64, 62);
    fill(WING, shade);
    c.restore();
  });
  mirror(() => {
    c.save();
    turn(mood === 'sad' ? -28 : 0, 82, 32);
    c.translate(84, 36);
    c.scale(bat.ears, bat.ears);
    c.translate(-84, -36);
    fill(EAR, coat);
    fill(INNER, INK.pink);
    c.restore();
  });
  oval(87, 102, 7, 6, shade);
  oval(113, 102, 7, 6, shade);
  fill(BODY, coat);
  c.globalAlpha = 0.55;
  oval(100, 90, 20, 10, INK.pink);
  c.globalAlpha = 1;
  face(c, mood, t, gaze, oval);
  if (bat.wears) WEAR[bat.wears]?.(c, oval);
  c.restore();
}

function face(c, mood, t, [gx, gy], oval) {
  const curve = (d) => {
    c.strokeStyle = INK.night;
    c.lineWidth = 3.4;
    c.lineCap = 'round';
    c.stroke(path(d));
  };
  const fang = (x, y) => {
    c.fillStyle = '#fff';
    c.fill(path(`M${x} ${y}l2.5 6l2.5-6Z`));
  };
  const look = mood === 'busy' ? [0, -3] : mood === 'sad' ? [0, 3] : [gx * 3.6, gy * 3];
  for (const x of [85, 115]) {
    if (mood === 'happy') curve(`M${x - 8} 56Q${x} 44 ${x + 8} 56`);
    else if (mood === 'shout' || mood === 'sleep' || t % 3.4 < 0.12) curve(`M${x - 8} 50Q${x} 57 ${x + 8} 50`);
    else {
      oval(x, 52, 10, 10, '#fff');
      oval(x + look[0], 52 + look[1], 5.4, 5.4, INK.night);
      oval(x + 1.6 + look[0], 50 + look[1], 1.8, 1.8, '#fff');
    }
  }
  c.globalAlpha = 0.8;
  oval(72.5, 65.5, 5.5, 3.5, INK.rose);
  oval(127.5, 65.5, 5.5, 3.5, INK.rose);
  c.globalAlpha = 1;
  if (mood === 'shout' || mood === 'happy' || mood === 'fly') {
    const open = mood === 'shout' ? 20 + Math.sin(t * 22) * 4 : 12;
    c.fillStyle = INK.night;
    c.fill(path(`M86 67Q100 63 114 67C114 ${67 + open} 107 ${70 + open} 100 ${70 + open}C93 ${70 + open} 86 ${67 + open} 86 67Z`));
    fang(91, 66);
    fang(105, 66);
  } else if (mood === 'sad') curve('M92 74Q100 67 108 74');
  else if (mood === 'listen') oval(100, 71, 4, 4, INK.night);
  else if (mood === 'sleep') oval(100, 72, 3, 2, INK.night);
  else {
    curve('M89 68Q100 77 111 68');
    fang(92.5, 70.5);
    fang(102.5, 70.5);
  }
}

/** Props that say who a bat is in a scene. */
const WEAR = {
  cap(c) {
    c.fillStyle = INK.night;
    c.fill(path('M72 32Q74 8 100 8T128 32Q100 24 72 32Z'));
    c.fillStyle = INK.butter;
    c.fill(path('M66 33Q100 20 134 33Q132 38 124 36Q100 29 76 36Q68 38 66 33Z'));
  },
  glasses(c) {
    c.strokeStyle = INK.night;
    c.lineWidth = 3;
    c.stroke(path('M74 52a11 11 0 1 0 22 0a11 11 0 1 0-22 0M104 52a11 11 0 1 0 22 0a11 11 0 1 0-22 0M96 51q4-3 8 0'));
  },
  mask(c) {
    c.globalAlpha = 0.92;
    c.fillStyle = INK.night;
    c.fill(path('M62 48Q100 34 138 48Q138 62 126 64Q110 66 100 57Q90 66 74 64Q62 62 62 48ZM85 43a9 9 0 1 0 .1 0ZM115 43a9 9 0 1 0 .1 0Z'), 'evenodd');
    c.globalAlpha = 1;
  },
  backpack(c) {
    c.fillStyle = INK.butter;
    c.fill(path('M70 74Q66 100 82 100L84 78ZM130 74Q134 100 118 100L116 78Z'));
  },
};

/** The rows of a chord, as coloured dots: low notes are ember, high ones violet. */
export const noteColor = (row, rows = 48) => [INK.ember, INK.teal, INK.violet][Math.min(2, Math.floor((row * 3) / rows))];
