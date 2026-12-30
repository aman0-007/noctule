import { Act } from './act.js';
import { dusk, workshop } from './backdrops.js';
import { COATS, INK, drawBat, noteColor } from './look.js';
import { places } from './places.js';
import { Phone } from './phone.js';
import { voice } from './room.js';
import { snippets } from './snippets.js';
import { audio, play, speaker } from './speaker.js';
import { Stage, calm } from './stage.js';
import { MAX_TEXT_BYTES, textBytes, textFrames } from './wire.js';

const $ = (id) => document.getElementById(id);
const element = (tag, props = {}, ...children) => {
  const made = Object.assign(document.createElement(tag), props);
  made.append(...children);
  return made;
};

$('sound').addEventListener('change', (e) => {
  speaker.mode = e.target.value;
  if (speaker.mode !== 'off') audio();
});

// The top: a message from Eep to Eeko

{
  const stage = new Stage($('hero'), { backdrop: dusk });
  const eep = stage.add({ x: 0.2, size: 0.36, max: 250, coat: COATS.eep });
  const eeko = stage.add({ x: 0.8, size: 0.36, max: 250, coat: COATS.eeko });
  const act = new Act(stage, $('hero-status'));
  const send = (text) => act.start(async (scene) => {
    stage.say(eep, text);
    scene.tell(textFrames(text).length > 1 ? 'A long one! It goes in several parts.' : 'Your message is now a sound.');
    await scene.wait(700);
    stage.say(eep, null);
    const done = await scene.text(eep, eeko, text, {
      onTry: ({ part, parts }) => parts > 1 && scene.tell(`Part ${part} of ${parts} is in the air.`),
      onTold(told) {
        stage.say(eeko, told, 'good');
        scene.tell('Eeko read it from the sound, and now answers.');
      },
    });
    eep.mood = eeko.mood = done ? 'happy' : 'sad';
    scene.tell(done ? 'It got there! Eep heard the answer, also by sound. Try your own words.' : 'No answer this time. Send it again.');
  });
  $('say').addEventListener('submit', (e) => {
    e.preventDefault();
    if (speaker.mode !== 'off') audio();
    if (fits()) send($('text').value.trim());
  });
  const fits = () => {
    const left = MAX_TEXT_BYTES - textBytes($('text').value.trim()).length;
    $('room').textContent = left;
    $('room').classList.toggle('over', left < 0);
    const ok = left >= 0 && left < MAX_TEXT_BYTES;
    $('say').querySelector('button').disabled = !ok;
    return ok;
  };
  $('text').addEventListener('input', () => {
    if (fits()) look($('text').value.trim());
  });
  if (!calm.matches) setTimeout(() => act.busy || send($('text').value.trim()), 900);
}

// The same message, taken apart

let shown;
const partOf = (bytes, i) => {
  const long = (bytes[0] >> 2 & 15) === 9;
  const from = long ? 7 : 6;
  if (i >= bytes.length - 2) return 'teal';
  if (i === 4 || i === 5) return 'ember';
  if (i < from) return 'night';
  return i < from + (bytes[3] & 63) ? 'moon' : 'none';
};
function look(text) {
  const [first, ...more] = textFrames(text, { nonce: textBytes(text).reduce((sum, b) => (sum * 31 + b) & 0xffff, 7) });
  shown = voice(first);
  $('tiles').replaceChildren(...[...text].map((letter) => element('span', {}, letter === ' ' ? '␣' : letter, element('small', {}, [...textBytes(letter)].join(' ')))));
  $('parcel').replaceChildren(...[...first].map((byte, i) => {
    const cell = element('i', { title: String(byte) });
    const part = partOf(first, i);
    cell.style.setProperty('--c', part === 'none' ? '#fff6e355' : `var(--${part})`);
    return cell;
  }));
  $('parcel-line').textContent = more.length
    ? `Too long for one parcel, so it goes in ${more.length + 1}. This is the first.`
    : `${first.length} bytes in all. Spare bytes are added on the way, to repair damage.`;
  $('notes-line').textContent = `${shown.notes.length} chords in ${shown.seconds.toFixed(1)} seconds, all between 15 and 19.5 kHz.`;
  drawNotes();
}
function drawNotes(playedShare = 1) {
  const canvas = $('notes');
  const { clientWidth: w, clientHeight: h } = canvas;
  if (!shown || !w) return;
  canvas.width = w * 2;
  canvas.height = h * 2;
  const c = canvas.getContext('2d');
  c.scale(2, 2);
  const slot = (w - 28) / shown.notes.length;
  shown.notes.forEach((chord, x) => chord.forEach((power, row) => {
    if (power < 0.2) return;
    c.globalAlpha = x / shown.notes.length < playedShare ? 0.4 + power * 0.6 : 0.15;
    c.fillStyle = noteColor(row);
    c.beginPath();
    c.roundRect(14 + x * slot + slot * 0.08, h - 16 - (row + 1) * ((h - 30) / 48), slot * 0.84, 5, 3);
    c.fill();
  }));
}
new ResizeObserver(() => drawNotes()).observe($('notes'));
look($('text').value.trim());
$('hear-notes').addEventListener('click', async () => {
  const start = performance.now();
  const { pcm, seconds } = shown;
  $('hear-notes').disabled = true;
  const over = play(pcm, 1, { forEars: true });
  const step = () => {
    const share = (performance.now() - start) / 1000 / seconds;
    drawNotes(share);
    if (share < 1) requestAnimationFrame(step);
  };
  step();
  await over;
  $('hear-notes').disabled = false;
});

// Places

{
  const section = $('place');
  const tabs = document.querySelector('.tabs');
  const part = (selector) => section.querySelector(selector);
  let stage;
  let act;
  const chips = (list) => part('.chips').replaceChildren(
    ...list.map(({ top, text, kind = '' }) => element('span', { className: kind }, element('b', {}, String(top)), text)),
  );
  const open = (place, { play: playNow = false } = {}) => {
    act?.stop();
    stage?.close();
    section.style.setProperty('--sky', place.sky);
    section.classList.toggle('dark', Boolean(place.dark));
    section.setAttribute('aria-labelledby', `tab-${place.id}`);
    part('h2').textContent = place.title;
    part('.words p').textContent = place.line;
    part('.code code').textContent = place.code;
    chips([]);
    for (const tab of tabs.children) {
      const on = tab.id === `tab-${place.id}`;
      tab.setAttribute('aria-selected', on);
      tab.tabIndex = on ? 0 : -1;
      if (on) tabs.scrollTo({ left: tab.offsetLeft - (tabs.clientWidth - tab.offsetWidth) / 2, behavior: calm.matches ? 'auto' : 'smooth' });
    }
    stage = new Stage(part('.stage'), { backdrop: place.backdrop });
    part('.status').textContent = 'Press a button and watch the sounds fly. Every one of them is real.';
    act = place.act = new Act(stage, part('.status'));
    const actions = place.build(stage, { chips });
    part('.buttons').replaceChildren(...actions.map(({ text, label, main, run }) => {
      const button = element('button', { className: main ? 'main' : '', textContent: text, onclick: () => act.start(run) });
      if (label) button.setAttribute('aria-label', label);
      return button;
    }));
    if (!playNow) return;
    $('places').scrollIntoView();
    if (!calm.matches) act.start(actions[0].run);
  };
  tabs.append(...places.map((place) => {
    const tab = element('button', { id: `tab-${place.id}`, role: 'tab', textContent: place.tab, onclick: () => open(place, { play: true }) });
    tab.setAttribute('aria-controls', 'place');
    return tab;
  }));
  tabs.addEventListener('keydown', (e) => {
    const step = { ArrowRight: 1, ArrowLeft: -1 }[e.key];
    if (!step) return;
    const next = tabs.children[(places.findIndex((p) => `tab-${p.id}` === e.target.id) + step + places.length) % places.length];
    next.focus();
    next.click();
  });
  open(places[0]);
}

// Trouble

{
  const state = { noise: 0, echo: 0 };
  const stage = new Stage($('lab'), { backdrop: workshop(state) });
  const eep = stage.add({ x: 0.24, size: 0.34, max: 220, coat: COATS.eep });
  const eeko = stage.add({ x: 0.76, size: 0.34, max: 220, coat: COATS.eeko });
  const act = new Act(stage, $('lab-status'));
  const name = (value, names) => names[Math.min(names.length - 1, Math.floor((value / 101) * names.length))];
  const read = () => {
    state.noise = 0.002 + ($('noise').value / 100) ** 1.5 * 0.13;
    state.echo = ($('echo').value / 100) * 0.7;
    $('noise-out').textContent = name($('noise').value, ['library', 'café', 'busy street', 'packed bus', 'drum practice']);
    $('echo-out').textContent = name($('echo').value, ['soft sofa', 'small room', 'stairwell', 'cathedral']);
  };
  for (const id of ['noise', 'echo']) $(id).addEventListener('input', read);
  read();
  const tries = [];
  const show = () => $('tries').replaceChildren(...tries.map(({ n, volume, speed, result }) => {
    const bar = element('i');
    bar.style.setProperty('--v', volume);
    bar.style.setProperty('--w', speed ? 1 : 1.8);
    bar.style.setProperty('--c', { read: 'var(--teal)', lost: 'var(--rose)' }[result] ?? 'var(--butter)');
    return element('li', {}, bar, `${speed ? '' : 'slower, '}${result ?? 'in the air'}`);
  }));
  $('lab-send').addEventListener('click', () => act.start(async (scene) => {
    tries.length = 0;
    show();
    if ($('headphones').checked) {
      eep.mood = 'sad';
      scene.say(eep, 'Disconnect your headphones', 'bad');
      scene.tell('In headphones the sound would never reach Eeko. The SDK notices before it plays anything, and says what to do.');
      return;
    }
    let inCall = $('phonecall').checked;
    if (inCall) scene.say(eeko, 'On a call…', 'bad');
    const done = await scene.text(eep, eeko, 'Meet at 6', {
      room: state,
      tries: 7,
      lose: () => inCall,
      onTry({ n, volume, speed }) {
        if (n === 3 && inCall) {
          inCall = false;
          scene.say(eeko, 'Bye! Listening again', 'good');
        }
        tries.push({ n, volume, speed });
        show();
        scene.tell(['First try, at half volume.', 'No answer. Again, louder.', 'Full volume now, and slower, so that each note is clearer.'][n - 1] ?? `Try ${n}. Eep does not give up for 20 seconds.`);
      },
      onPart({ n, arrived }) {
        tries[n - 1].result = arrived ? 'read' : 'lost';
        show();
      },
      onTold: (text) => scene.say(eeko, text, 'good'),
    });
    eep.mood = eeko.mood = done ? 'happy' : 'sad';
    scene.tell(done
      ? `Read on try ${tries.findIndex((t) => t.result === 'read') + 1}. ${tries.length > 1 ? 'The repeats saved it.' : 'Turn up the noise or the echo and send again.'}`
      : 'Too much, even for bats. The app now says “no answer” and suggests moving closer.');
  }));
}

// A real phone

const portraits = [...document.querySelectorAll('.portrait')].map((canvas) => {
  canvas.width = 400;
  canvas.height = 240;
  return { canvas, bat: { mood: canvas.dataset.mood ?? 'calm', coat: COATS[canvas.dataset.bat] } };
});
{
  const [eep, eeko] = portraits.filter((p) => $('phone').contains(p.canvas)).map((p) => p.bat);
  const phone = new Phone();
  let sending;
  let listening = false;
  const micProblem = (e) => (e.name === 'NotAllowedError' ? 'The microphone is not allowed here.' : 'There is no microphone here.');
  const stopListening = () => {
    listening = false;
    phone.onFrame = () => {};
    phone.close();
    phone.stream = null;
    eeko.mood = 'calm';
    $('level').style.width = 0;
    $('from-phone').textContent = 'Start listening';
    $('from-status').textContent = 'Not listening.';
  };
  $('to-phone').addEventListener('submit', async (e) => {
    e.preventDefault();
    const button = e.target.querySelector('button');
    if (sending) return sending.abort();
    const text = $('phone-text').value.trim();
    const size = textBytes(text).length;
    const status = $('to-status');
    if (!size || size > MAX_TEXT_BYTES) return (status.textContent = 'Write between 1 and 280 letters.');
    if (listening) stopListening();
    audio();
    sending = new AbortController();
    button.textContent = 'Stop';
    let note = '';
    try {
      await phone.open();
    } catch (problem) {
      note = `${micProblem(problem)} So this page cannot hear the answer. `;
    }
    try {
      const result = await phone.send(text, ({ part, parts, n }) => {
        eep.mood = 'shout';
        status.textContent = `${note}Playing${parts > 1 ? ` part ${part} of ${parts}` : ''}${n > 1 ? `, try ${n}` : ''}…`;
      }, sending.signal);
      eep.mood = { delivered: 'happy', 'no reply': 'sad' }[result] ?? 'calm';
      status.textContent = {
        delivered: 'It got there! The app answered by sound.',
        sent: `${note}Look at the phone: did the message arrive?`,
        'no reply': 'No answer. Turn the volume up, move closer, and check that the app is listening.',
        stopped: 'Stopped.',
      }[result];
    } finally {
      phone.close();
      phone.stream = null;
      sending = null;
      button.textContent = 'Send';
    }
  });
  $('from-phone').addEventListener('click', async () => {
    if (listening) return stopListening();
    sending?.abort();
    audio();
    try {
      await phone.open();
    } catch (problem) {
      eeko.mood = 'sad';
      $('from-status').textContent = `${micProblem(problem)} Allow it in the browser, or open this website in its own tab.`;
      return;
    }
    listening = true;
    eeko.mood = 'listen';
    $('from-phone').textContent = 'Stop listening';
    $('from-status').textContent = 'All ears. Now send something from the app.';
    phone.onSound = (samples) => {
      const loud = Math.sqrt(samples.reduce((sum, x) => sum + x * x, 0) / samples.length);
      $('level').style.width = `${Math.min(100, Math.max(0, (20 * Math.log10(loud + 1e-6) + 80) * 1.6))}%`;
    };
    phone.listen(({ text, part, parts, isNew }) => {
      if (text !== null) {
        $('heard').prepend(element('li', { textContent: text }));
        $('from-status').textContent = 'Got one! Eeko is answering by sound.';
        eeko.mood = 'happy';
        setTimeout(() => listening && (eeko.mood = 'listen'), 3000);
      } else if (isNew && parts) $('from-status').textContent = `Part ${part} of ${parts} is here.`;
    });
  });
}

// Code

{
  const pick = document.querySelector('.pick');
  const open = (i) => {
    $('snippet').textContent = snippets[i].code;
    [...pick.children].forEach((tab, at) => tab.setAttribute('aria-selected', at === i));
  };
  pick.append(...snippets.map(({ name }, i) => element('button', { role: 'tab', textContent: name, onclick: () => open(i) })));
  open(0);
  $('copy').addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText($('snippet').textContent);
      $('copy').textContent = 'Copied';
    } catch {
      getSelection().selectAllChildren($('snippet'));
      $('copy').textContent = 'Selected';
    }
    setTimeout(() => ($('copy').textContent = 'Copy'), 1500);
  });
}

// Good night: tap the colony to wake someone up

{
  const stage = new Stage($('goodnight'), {
    backdrop(c, w, g, t) {
      c.fillStyle = INK.moon;
      c.beginPath();
      c.arc(w * 0.5, g * 0.44, Math.min(w * 0.24, g * 0.36), 0, 7);
      c.fill();
      for (let i = 0; i < 3; i++) {
        c.fillStyle = INK.night;
        c.globalAlpha = 1 - ((t * 0.3 + i / 3) % 1);
        c.font = `800 ${16 + i * 5}px "Baloo 2", sans-serif`;
        c.fillText('z', w * 0.5 + 6 + i * 13, g * 0.6 - ((t * 0.3 + i / 3) % 1) * 46);
      }
      c.globalAlpha = 1;
    },
  });
  for (const [x, coat, size] of [[0.1, COATS.plum, 0.13], [0.27, COATS.rust, 0.17], [0.42, COATS.eep, 0.26], [0.6, COATS.eeko, 0.26], [0.76, COATS.moss, 0.17], [0.91, COATS.slate, 0.13]]) {
    stage.add({ x, coat, size, max: size * 760, mood: 'sleep' });
  }
}

// Eep flies along the top as you read, until it meets Eeko at the end

{
  const canvas = $('flight');
  const c = canvas.getContext('2d');
  const eep = { mood: 'fly', coat: COATS.eep };
  const eeko = { mood: 'listen', coat: COATS.eeko };
  let at = 0;
  const step = (now) => {
    const w = canvas.clientWidth;
    if (canvas.width !== w * 2) [canvas.width, canvas.height] = [w * 2, 76];
    const goal = Math.min(1, scrollY / Math.max(1, document.documentElement.scrollHeight - innerHeight));
    const moving = Math.abs(goal - at) > 0.002;
    at += (goal - at) * (calm.matches ? 1 : 0.08);
    const time = calm.matches ? 1 : now / 1000;
    c.setTransform(2, 0, 0, 2, 0, 0);
    c.clearRect(0, 0, w, 38);
    const x = 40 + at * (w - 136);
    c.fillStyle = INK.butter;
    for (let i = 40; i < w - 60; i += 14) {
      c.globalAlpha = i < x ? 0.9 : 0.25;
      c.beginPath();
      c.arc(i, 20, 2, 0, 7);
      c.fill();
    }
    c.globalAlpha = 1;
    const there = at > 0.985;
    eeko.mood = there ? 'happy' : 'listen';
    eep.mood = there ? 'happy' : moving ? 'fly' : 'calm';
    c.save();
    c.translate(w - 40, 35);
    drawBat(c, eeko, time, 50);
    c.restore();
    c.save();
    c.translate(x, 35 + (moving ? Math.sin(time * 6) * 2 : 0));
    c.rotate(moving ? Math.sign(goal - at) * 0.16 : 0);
    drawBat(c, eep, time + 1, 50, [1, 0]);
    c.restore();
    for (const { canvas: paper, bat } of portraits) {
      const p = paper.getContext('2d');
      p.setTransform(2, 0, 0, 2, 0, 0);
      p.clearRect(0, 0, 200, 120);
      p.translate(100, 116);
      drawBat(p, bat, time, 196);
    }
    requestAnimationFrame(step);
  };
  requestAnimationFrame(step);
}

