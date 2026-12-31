import type { Listening } from '../src';

type Started = { id: number; method: string; args: any };

const mockStarted: Started[] = [];
const mockCancelled: number[] = [];
let mockEmit: (json: string) => void = () => {};
let mockSupported = true;

jest.mock('../src/NativeNoctule', () => ({
  __esModule: true,
  get default() {
    if (!mockSupported) return null;
    return {
      start: (id: number, method: string, args: any) => mockStarted.push({ id, method, args }),
      cancel: (id: number) => mockCancelled.push(id),
      onEvent: (listener: (json: string) => void) => {
        mockEmit = listener;
        return { remove() {} };
      },
    };
  },
}));

import { Noctule, NoctuleError } from '../src';

const issuer = { domainId: 7, secret: 'c2VjcmV0' };
const key = { ...issuer, subjectId: 281474976710655 };

const last = () => mockStarted[mockStarted.length - 1]!;
const emit = (type: string, value: unknown = null, id = last().id) => mockEmit(JSON.stringify({ id, type, value }));
const cancelledEvent = { code: 'cancelled', message: '', problem: null };

beforeEach(() => {
  mockStarted.length = 0;
  mockCancelled.length = 0;
  mockSupported = true;
});

test('a text reports progress and its result', async () => {
  const onProgress = jest.fn();
  const sending = Noctule.send('hi', { tryForMs: 5000, onProgress });
  expect(last()).toMatchObject({ method: 'send', args: { text: 'hi', tryForMs: 5000 } });
  expect(last().args).not.toHaveProperty('onProgress');
  emit('value', { step: 'playing', attempt: 2, part: 1, parts: 1 });
  emit('done', { status: 'delivered', error: null });
  expect(await sending).toEqual({ status: 'delivered' });
  expect(onProgress).toHaveBeenCalledWith({ step: 'playing', attempt: 2, part: 1, parts: 1 });
});

test('results of calls that overlap are not mixed up', async () => {
  const first = Noctule.pruneExpired();
  const id = last().id;
  const second = Noctule.pruneExpired();
  emit('done', 2);
  emit('done', 1, id);
  expect(await Promise.all([first, second])).toEqual([1, 2]);
});

test('an audio failure says what to do', async () => {
  const problem = { code: 'speakerMuted', advice: 'Turn it up.' };
  const sending = Noctule.sendToken(key);
  emit('done', { status: 'failed', error: { code: 'audio', message: 'Turn it up.', problem } });
  expect((await sending).error?.problem).toEqual(problem);
});

test('mistakes reject with a NoctuleError', async () => {
  const sending = Noctule.send('');
  emit('error', { code: 'invalidArgument', message: 'text is empty', problem: null });
  await expect(sending).rejects.toBeInstanceOf(NoctuleError);
  await expect(sending).rejects.toMatchObject({ code: 'invalidArgument', message: 'text is empty' });
});

test('stopping turns the microphone off and reports nothing more', async () => {
  const heard: string[] = [];
  const listening = Noctule.messages((text) => heard.push(text));
  emit('value', 'one');
  listening.stop();
  listening.stop();
  emit('value', 'late');
  emit('error', cancelledEvent);
  await listening.ended;
  expect(heard).toEqual(['one']);
  expect(mockCancelled).toEqual([last().id]);
});

test('stop() ends listening quietly', async () => {
  const onError = jest.fn();
  const listening = Noctule.messages(() => {}, onError);
  emit('error', cancelledEvent);
  await listening.ended;
  expect(onError).not.toHaveBeenCalled();
});

test('real errors reach onError, or reject without one', async () => {
  const onError = jest.fn();
  const listening = Noctule.listen([issuer], () => {}, { onError });
  expect(last().args).toEqual({ keys: [issuer] });
  emit('error', { code: 'busy', message: 'busy' });
  await listening.ended;
  expect(onError.mock.calls[0][0].code).toBe('busy');

  const { ended }: Listening = Noctule.messages(() => {});
  emit('error', { code: 'busy', message: 'busy' });
  await expect(ended).rejects.toMatchObject({ code: 'busy' });
});

test('roll call reports who came and ends by itself', async () => {
  const seen: string[] = [];
  const { ended } = Noctule.rollCall([issuer], [1, 2], (event) => seen.push(`${event.type} ${event.subjectId}`), {
    rounds: 1,
  });
  expect(last().args).toEqual({ keys: [issuer], subjectIds: [1, 2], rounds: 1 });
  emit('value', { type: 'accepted', subjectId: 1, token: null });
  emit('value', { type: 'missing', subjectId: 2 });
  emit('done');
  await ended;
  expect(seen).toEqual(['accepted 1', 'missing 2']);
});

test('challenge() asks its own gate', () => {
  const gate = Noctule.listenForChallenges([issuer], () => {});
  const { id } = last();
  void gate.challenge();
  expect(last()).toMatchObject({ method: 'challenge', args: { listener: id } });
  gate.stop();
  expect(mockCancelled).toEqual([id]);
});

test('other systems get a clear error', async () => {
  mockSupported = false;
  await expect(Noctule.send('hi')).rejects.toMatchObject({ code: 'unsupported' });
  await expect(Noctule.requestMicrophone()).resolves.toBe(false);
});

test('the ready-made screen gets its arguments and returns the result', async () => {
  const people = [{ subjectId: 1, name: 'Asha' }];
  const calling = Noctule.openScreen({ type: 'takeAttendance', keys: [issuer], people, title: 'Physics' });
  expect(last()).toMatchObject({
    method: 'openScreen',
    args: { type: 'takeAttendance', keys: [issuer], people, title: 'Physics' },
  });
  emit('done', { status: 'checked', subjectIds: [1] });
  expect(await calling).toEqual({ status: 'checked', subjectIds: [1] });
});
