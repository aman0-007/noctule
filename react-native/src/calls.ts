import type { EventSubscription } from 'react-native';
import Native from './NativeNoctule';
import { NoctuleError } from './types';

type Call = {
  onValue: (value: any) => void;
  resolve: (value: any) => void;
  reject: (error: NoctuleError) => void;
};

const running = new Map<number, Call>();
let lastId = 0;
let events: EventSubscription | undefined;

function onEvent(json: string) {
  const { id, type, value } = JSON.parse(json, (_, field) => field ?? undefined);
  const call = running.get(id);
  if (!call) return;
  if (type === 'value') return call.onValue(value);
  running.delete(id);
  if (type === 'done') call.resolve(value);
  else call.reject(new NoctuleError(value));
}

/** Numbers the calls to the Android side and hands out its answers. */
export function start<T>(method: string, args: object, onValue: (value: any) => void = () => {}) {
  const id = ++lastId;
  const result = new Promise<T>((resolve, reject) => {
    if (!Native) {
      const message = 'Noctule works only on Android phones. If this is one, rebuild the app after installing it.';
      throw new NoctuleError({ code: 'unsupported', message });
    }
    events ??= Native.onEvent(onEvent);
    running.set(id, { onValue, resolve, reject });
    Native.start(id, method, args);
  });
  return { id, result };
}

/** Reports no more values, and turns the microphone off. The result resolves with undefined. */
export function cancel(id: number) {
  const call = running.get(id);
  if (!call) return;
  running.delete(id);
  Native?.cancel(id);
  call.resolve(undefined);
}
