// Where people would use Noctule. Each place is a stage with real signed tickets, calls and texts.
import * as scenery from './backdrops.js';
import { COATS, INK } from './look.js';
import { hear, voice } from './room.js';
import * as wire from './wire.js';

const DOMAIN = 0x1234;
const { STATUS } = wire;
const issuerKey = wire.randomBytes(32);
const keyOf = (subject, purpose) => wire.deriveKey(issuerKey, DOMAIN, subject, purpose);
const clock = (seconds) => (seconds < 60 ? `${Math.round(seconds)} s` : `${Math.floor(seconds / 60)} min ${Math.round(seconds % 60)} s`);

/** [who] presents [token] to [gate], which answers. Resolves to the status that [who] can trust, or null. */
async function present(scene, who, gate, verifier, key, token, options = {}) {
  const { heard } = await scene.sound(who, [gate], token, options);
  const decision = heard && await verifier.check(heard.frame, options);
  if (!decision) return null;
  await scene.wait(200 / (options.fast ?? 1));
  const answer = await scene.sound(gate, [who], decision.ack, options);
  return answer.heard && wire.readAck(key, token, answer.heard.frame);
}

const ticket = {
  id: 'ticket', tab: 'Bus ticket', sky: INK.butter, backdrop: scenery.bus,
  title: 'Show a ticket on the bus',
  line: 'Hold the phone near the driver’s. The ticket is signed, works once, and needs no signal in the tunnel.',
  code: 'noctule.sendToken(ticketKey)',
  build(stage) {
    const rider = stage.add({ x: 0.22, coat: COATS.eep });
    const driver = stage.add({ x: 0.72, coat: COATS.eeko, wears: 'cap' });
    const verifier = new wire.Verifier(issuerKey, DOMAIN);
    let number = 41;
    const show = async (scene, subject, key) => {
      const token = await wire.newToken(key, DOMAIN, subject);
      scene.tell(`Ticket ${subject} is on its way. It is good for about a minute, and only once.`);
      const status = await present(scene, rider, driver, verifier, key, token);
      const good = status === STATUS.VERIFIED;
      driver.mood = rider.mood = good ? 'happy' : 'sad';
      if (status === null) {
        scene.say(driver, '…', 'think');
        scene.tell('The signature is wrong, so the driver’s phone gives no answer at all.');
      } else {
        scene.say(driver, good ? `Ticket ${subject} is real` : 'Already used!', good ? 'good' : 'bad');
        scene.say(rider, good ? 'I’m in!' : 'Oh.', good ? 'good' : 'bad');
        scene.tell(good ? 'The answer is signed too, so nobody can fake a “yes”.' : 'A copy of a used ticket is a different sound, but the same ticket. It is refused.');
      }
    };
    return [
      { text: 'Show a ticket', main: true, run: async (scene) => show(scene, ++number, await keyOf(number)) },
      { text: 'Use it again', run: async (scene) => show(scene, number, await keyOf(number)) },
      { text: 'Try a fake one', run: (scene) => show(scene, 7, wire.randomBytes(32)) },
    ];
  },
};

const crowd = {
  id: 'crowd', tab: 'Crowd at a gate', sky: INK.lilac, backdrop: scenery.fair,
  title: 'Let a whole queue in',
  line: 'Only one phone can talk at a time. So everyone stays quiet, and the gate calls them one by one.',
  code: 'noctule.admitCrowd(keys, domainId)',
  build(stage, { chips }) {
    const FAST = 6;
    const gate = stage.add({ x: 0.86, size: 0.22, max: 150, coat: COATS.eeko, wears: 'cap' });
    const coats = Object.values(COATS).filter((coat) => coat !== COATS.eeko);
    let queue = [];
    const line = (count) => {
      queue.forEach((bat) => stage.remove(bat));
      queue = Array.from({ length: count }, (_, i) => stage.add({
        x: 0.07 + (i % 6) * 0.115 + (i > 5 ? 0.055 : 0), lift: i > 5 ? 0.2 : 0, size: 0.15, max: 100, coat: coats[i % coats.length], subject: i + 1,
      }));
      // Those at the back are drawn first.
      stage.bats.sort((a, b) => b.lift - a.lift);
    };
    line(8);
    const open = (count) => async (scene) => {
      line(count);
      chips([]);
      const verifier = new wire.Verifier(issuerKey, DOMAIN);
      let seconds = 0;
      let waiting = [...queue];
      const inside = [];
      while (waiting.length) {
        const turns = Math.max(4, Math.min(16, waiting.length * 2));
        scene.tell(`“Who is waiting? Pick one of ${turns} turns.”  ${inside.length} of ${count} are in.`);
        const asked = await scene.sound(gate, waiting, wire.call(DOMAIN, turns), { fast: FAST });
        const hellos = waiting.map((bat) => ({ bat, turn: Math.floor(Math.random() * turns), sound: voice(wire.hello(DOMAIN, bat.subject)) }));
        const length = hellos[0].sound.seconds + 0.15;
        for (const bat of waiting) bat.mood = 'calm';
        await Promise.all(hellos.map(async ({ bat, turn, sound }) => {
          await scene.wait((turn * length * 1000) / FAST);
          bat.mood = 'shout';
          await scene.stage.fly(bat, [gate], sound.notes, (sound.seconds * 1000) / FAST);
          bat.mood = hellos.some((other) => other.bat !== bat && other.turn === turn) ? 'sad' : 'calm';
        }));
        scene.alive();
        // All of them together, as one sound: those who picked the same turn drown each other out.
        const heard = hear(hellos.map(({ sound, turn }) => ({ pcm: sound.pcm, at: turn * length })));
        const next = heard.map((x) => wire.subjectOf(x.frame)).map((id) => waiting.find((bat) => bat.subject === id)).filter(Boolean);
        seconds += asked.sound.seconds + turns * length;
        const clash = waiting.length - next.length;
        if (clash) scene.tell(`${clash} talked at the same time and must try again. ${next.length} were heard.`);
        await scene.wait(500);
        for (const bat of next) {
          const key = await keyOf(bat.subject);
          scene.tell(`“Number ${bat.subject}, please!”  ${inside.length} of ${count} are in.`);
          await scene.sound(gate, [bat], wire.call(DOMAIN, 0, bat.subject), { fast: FAST });
          const status = await present(scene, bat, gate, verifier, key, await wire.newToken(key, DOMAIN, bat.subject), { fast: FAST });
          seconds += 3.5;
          if (status !== STATUS.VERIFIED) continue;
          bat.mood = 'happy';
          bat.faded = true;
          inside.push(bat.subject);
          chips(inside.map((id) => ({ top: id, text: 'in', kind: 'good' })));
        }
        waiting = waiting.filter((bat) => !bat.faded);
      }
      gate.mood = 'happy';
      scene.say(gate, 'All in!', 'good');
      scene.tell(`${count} phones in about ${clock(seconds)} of real time. This picture ran ${FAST} times faster.`);
    };
    return [
      { text: 'Open the gate for 8', main: true, run: open(8) },
      { text: '4', label: 'Open the gate for 4', run: open(4) },
      { text: '12', label: 'Open the gate for 12', run: open(12) },
    ];
  },
};

const attendance = {
  id: 'attendance', tab: 'Class attendance', sky: '#b9e8ca', backdrop: scenery.classroom,
  title: 'Take attendance without shouting names',
  line: 'The teacher’s phone calls every number, and each student’s phone answers with a signed pass. Tap a bat to send it home first.',
  code: 'noctule.rollCall(keys, domainId, classList)',
  build(stage, { chips }) {
    const FAST = 4;
    const teacher = stage.add({ x: 0.13, size: 0.26, max: 170, coat: COATS.eeko, wears: 'glasses' });
    const coats = Object.values(COATS).filter((coat) => coat !== COATS.eeko);
    const students = Array.from({ length: 8 }, (_, i) => stage.add({
      x: 0.38 + (i % 4) * 0.165 + (i > 3 ? -0.04 : 0), lift: i > 3 ? 0.24 : 0, size: 0.17, max: 112, coat: coats[i % coats.length], subject: i + 1,
    }));
    stage.bats.sort((a, b) => b.lift - a.lift);
    students[2].faded = students[5].faded = true;
    const list = (marks = {}) => chips(students.map((s) => marks[s.subject] ?? { top: s.subject, text: s.faded ? 'at home' : 'in class' }));
    list();
    stage.onPoke = (bat) => {
      if (!bat.subject || this.act.busy) return false;
      bat.faded = !bat.faded;
      list();
      return true;
    };
    return [{
      text: 'Call the roll', main: true, async run(scene) {
        const verifier = new wire.Verifier(issuerKey, DOMAIN, { singleUse: false });
        const marks = {};
        const mark = (id, text, kind) => {
          marks[id] = { top: id, text, kind };
          list(marks);
        };
        for (let round = 1; round <= 2; round++) {
          for (const student of students) {
            const id = student.subject;
            if (marks[id]?.kind === 'good') continue;
            scene.tell(round === 1 ? `“Number ${id}?”` : `“Number ${id}? Last chance!”`);
            mark(id, 'calling', 'now');
            const { heard } = await scene.sound(teacher, [student], wire.call(DOMAIN, 0, id), { fast: FAST });
            let status = null;
            if (!student.faded && heard && wire.subjectOf(heard.frame) === id) {
              const key = await keyOf(id);
              status = await present(scene, student, teacher, verifier, key, await wire.newToken(key, DOMAIN, id), { fast: FAST });
            } else await scene.wait(350);
            student.mood = status === STATUS.VERIFIED ? 'happy' : 'sleep';
            if (status === STATUS.VERIFIED) mark(id, 'here', 'good');
            else mark(id, round === 1 ? 'no answer' : 'missing', round === 1 ? '' : 'bad');
          }
        }
        const here = Object.values(marks).filter((m) => m.kind === 'good').length;
        teacher.mood = 'happy';
        scene.say(teacher, `${here} of 8 are here`, 'good');
        scene.tell('A recording of an old pass is refused. A live phone call to a friend could still pass the sound on, so this makes cheating harder, not impossible.');
      },
    }];
  },
};

const rooms = [
  { name: 'Fossils', color: '#ffd9a8', draw: scenery.PICTURES.fossil, coat: COATS.rust },
  { name: 'Planets', color: '#cdbbf8', draw: scenery.PICTURES.planet, coat: COATS.plum },
  { name: 'Boats', color: '#a9dcf3', draw: scenery.PICTURES.boat, coat: COATS.slate },
];
const museum = {
  id: 'museum', tab: 'Museum rooms', sky: '#ffd9a8', backdrop: scenery.museum(rooms),
  title: 'Know which room you are in',
  line: 'High notes barely get through walls. So a phone hears only the room it is standing in, which GPS cannot tell indoors.',
  code: 'noctule.listen(keys, domainId)',
  build(stage) {
    const guides = rooms.map((room, i) => stage.add({ x: (i + 0.24) / 3, lift: 0.22, size: 0.15, max: 100, coat: room.coat }));
    const visitor = stage.add({ x: 0.5, size: 0.2, max: 140, coat: COATS.eeko });
    const verifier = new wire.Verifier(issuerKey, DOMAIN, { purpose: 'broadcast', singleUse: false });
    const walk = (to) => async (scene) => {
      const goal = (to + 0.62) / 3;
      const from = visitor.x;
      visitor.mood = 'fly';
      scene.tell(`Eeko goes to room ${to + 1}. Every room keeps saying its own name.`);
      for (let i = 1; i <= 30; i++) {
        visitor.x = from + (goal - from) * (i / 30);
        visitor.lift = Math.sin((i / 30) * Math.PI) * 0.25;
        await scene.wait(22);
      }
      const sounds = await Promise.all(guides.map(async (guide, i) => {
        const key = await keyOf(i + 1, 'broadcast');
        return scene.sound(guide, i === to ? [visitor] : [], await wire.newToken(key, DOMAIN, i + 1), { fast: i === to ? 1 : 1.01 });
      }));
      const room = await verifier.check(sounds[to].heard?.frame);
      guides.forEach((guide) => (guide.mood = 'calm'));
      visitor.mood = room ? 'happy' : 'sad';
      if (!room) return;
      scene.say(visitor, `Room ${room.subject}: ${rooms[room.subject - 1].name}`, 'good');
      scene.tell('The app can now open the right page or audio guide. Eeko only listened, and nobody knows it was there.');
    };
    return rooms.map((room, i) => ({ text: `${room.name}`, label: `Walk to the room with ${room.name.toLowerCase()}`, main: i === 0, run: walk(i) }));
  },
};

const live = {
  id: 'live', tab: 'Stop recordings', sky: INK.sky, backdrop: scenery.vault,
  title: 'Catch someone with a recording',
  line: 'The door asks a new question every time. Only a phone with the real key can answer it, and an old answer is worth nothing.',
  code: 'noctule.respondToChallenge(domainId, ticketKey)',
  build(stage) {
    const guest = stage.add({ x: 0.17, size: 0.24, max: 160, coat: COATS.eep });
    const thief = stage.add({ x: 0.45, size: 0.2, max: 130, coat: COATS.plum, wears: 'mask' });
    const door = stage.add({ x: 0.8, size: 0.24, max: 160, coat: COATS.eeko });
    const verifier = new wire.Verifier(issuerKey, DOMAIN, { singleUse: false });
    let tape = null;
    const ask = async (scene, who) => {
      const challenge = wire.newChallenge(DOMAIN);
      const question = [...challenge.subarray(3, 6)].map((b) => b.toString(16).padStart(2, '0')).join('').toUpperCase();
      scene.say(door, `Question ${question}`, 'think');
      scene.tell('The door plays a random question.');
      const { heard } = await scene.sound(door, [who, thief], challenge);
      await scene.wait(200);
      return heard && challenge;
    };
    const answer = async (scene, token, challenge, who, key) => {
      const status = await present(scene, who, door, verifier, key, token, { challenge });
      const good = status === STATUS.VERIFIED;
      door.mood = who.mood = good ? 'happy' : 'sad';
      return good;
    };
    const record = async (scene) => {
      const key = await keyOf(5);
      const challenge = await ask(scene, guest);
      const token = await wire.newToken(key, DOMAIN, 5, { challenge });
      scene.tell('Eep signs an answer to exactly that question. Someone is listening in…');
      const good = await answer(scene, token, challenge, guest, key);
      if (good) {
        scene.say(door, 'Welcome, Eep', 'good');
        scene.say(thief, 'Got it on tape!', 'bad');
        thief.mood = 'happy';
        tape = token;
      }
      scene.tell('Eep is in. The thief has recorded the whole answer. Now try to use it.');
    };
    return [
      { text: 'Answer live', main: true, run: record },
      { text: 'Play the recording', async run(scene) {
        if (!tape) await record(scene);
        await scene.wait(tape ? 0 : 900);
        const key = await keyOf(5);
        const challenge = await ask(scene, thief);
        scene.tell('The thief plays the recording of Eep.');
        if (!await answer(scene, tape, challenge, thief, key)) {
          scene.say(door, 'That was the old question', 'bad');
          scene.tell('The recording answers a question nobody asked this time, so the door stays shut and silent.');
        }
      } },
    ];
  },
};

const STORY = 'The bridge is out. Take the left path to the hut. We have soup, blankets and a radio.';
const trail = {
  id: 'trail', tab: 'No network', sky: '#4a4f8f', dark: true, backdrop: scenery.mountains,
  title: 'Leave a message where there is no network',
  line: 'On a mountain, in a plane or in a basement. Long texts go in parts, and only a part that got lost is sent again.',
  code: 'noctule.send("The bridge is out…")',
  build(stage, { chips }) {
    const hiker = stage.add({ x: 0.24, coat: COATS.eep, wears: 'backpack' });
    const camper = stage.add({ x: 0.7, coat: COATS.eeko });
    const go = (lose) => async (scene) => {
      const parts = wire.textFrames(STORY).length;
      const state = Array.from({ length: parts }, (_, i) => ({ top: i + 1, text: 'waiting' }));
      chips(state);
      scene.say(hiker, STORY);
      scene.tell(`${STORY.length} letters are too long for one parcel, so they go in ${parts}.`);
      await scene.wait(1200);
      const done = await scene.text(hiker, camper, STORY, {
        lose,
        onTry({ part, n }) {
          scene.say(hiker, null);
          state[part - 1] = { top: part, text: n > 1 ? `try ${n}` : 'flying', kind: 'now' };
          chips(state);
          scene.tell(n > 1 ? `Part ${part} got no answer. Only that part goes again, louder.` : `Part ${part} of ${parts}`);
        },
        onPart({ part, arrived }) {
          state[part - 1] = { top: part, text: arrived ? 'here' : 'lost', kind: arrived ? 'good' : 'bad' };
          chips(state);
        },
        onTold: (text) => scene.say(camper, text, 'good'),
      });
      hiker.mood = camper.mood = done ? 'happy' : 'sad';
      scene.tell(done ? 'Every part arrived, so the text appears. Half a message is never shown.' : 'No answer. The phones are too far apart.');
    };
    return [
      { text: 'Send the message', main: true, run: go(() => false) },
      { text: 'Lose part 2 on the way', run: go((part, n) => part === 1 && n === 1) },
    ];
  },
};

const announce = {
  id: 'announce', tab: 'Announcements', sky: INK.rose, backdrop: scenery.station,
  title: 'Tell everyone at once',
  line: 'One speaker, any number of phones. They all show the text and stay silent, so nobody talks over anybody.',
  code: 'noctule.send("All aboard", waitForReply = false)',
  build(stage) {
    const guard = stage.add({ x: 0.14, size: 0.25, max: 170, coat: COATS.eep, wears: 'cap' });
    const coats = [COATS.eeko, COATS.plum, COATS.moss, COATS.slate, COATS.rust, COATS.eeko];
    const people = coats.map((coat, i) => stage.add({ x: 0.4 + (i % 3) * 0.23 - (i > 2 ? 0.07 : 0), lift: i > 2 ? 0.22 : 0, size: 0.17, max: 112, coat }));
    stage.bats.sort((a, b) => b.lift - a.lift);
    const tell = (text) => async (scene) => {
      scene.say(guard, text);
      scene.tell('One sound, played once. Nobody is asked to answer.');
      const [bytes] = wire.textFrames(text, { wantsReply: false });
      const { sound } = await scene.sound(guard, people, bytes, { n: 3, speed: 1 });
      // Every phone hears its own copy, quieter and noisier the further away it is.
      const got = people.filter((bat, i) => {
        const heard = hear([{ pcm: sound.pcm, volume: 1 - i * 0.1 }], { noise: 0.01 + i * 0.005 })[0];
        const ok = heard && new wire.TextReader().read(heard.frame)?.text === text;
        bat.mood = ok ? 'happy' : 'sad';
        return ok;
      });
      guard.mood = 'happy';
      scene.say(guard, null);
      scene.say(people[1], text, 'good');
      scene.tell(`${got.length} of ${people.length} phones show “${text}”. Each one decoded the sound by itself.`);
    };
    return [
      { text: 'Doors are closing', main: true, run: tell('Doors are closing') },
      { text: 'Now on platform 4', run: tell('Now on platform 4') },
      { text: 'Lost: one red hat', run: tell('Lost: one red hat') },
    ];
  },
};

export const places = [ticket, crowd, attendance, museum, live, trail, announce];
