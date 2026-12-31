import { PermissionsAndroid, Platform } from 'react-native';
import { cancel, start } from './calls';
import {
  NoctuleError,
  type AudioProblem,
  type GateEvent,
  type GateOptions,
  type IssuerKey,
  type Listening,
  type NoctuleKey,
  type NoctuleScreen,
  type Purpose,
  type Redemption,
  type ScreenResult,
  type SendOptions,
  type SendResult,
  type Settings,
  type TicketResult,
  type TokenKey,
  type TokenOptions,
  type WaitOptions,
} from './types';

export * from './types';

type OnError = (error: NoctuleError) => void;

/** The longest text that `send` accepts, in bytes of UTF-8: 280 English letters, or about 90 Hindi ones. */
export const MAX_TEXT_BYTES = 280;

function call<T>(method: string, args: object = {}, onValue?: (value: any) => void): Promise<T> {
  return start<T>(method, args, onValue).result;
}

function listenTo<T>(method: string, args: object, onValue: (value: T) => void, onError?: OnError): Listening {
  const { id, result } = start<void>(method, args, onValue);
  return listening(id, result, onError);
}

function listening(id: number, result: Promise<void>, onError?: OnError): Listening {
  const ended = result.catch((error: NoctuleError) => {
    if (error.code === 'cancelled') return;
    if (!onError) throw error;
    onError(error);
  });
  return { stop: () => cancel(id), ended };
}

/**
 * Sends and hears near-ultrasonic sound.
 *
 * The microphone and speaker do one thing at a time: apart from `send` during `messages`, end one call before
 * starting the next, or it fails with the code `busy`. Methods that listen return a `Listening`; call its `stop`
 * when your screen closes, for example from the cleanup of `useEffect`.
 *
 * Listen only while your screen is visible. In the background, Android gives apps silence.
 */
export const Noctule = {
  /** Changes the settings. Optional. Ends whatever is running. */
  configure: (settings: Settings) => call<void>('configure', settings),

  /** Asks for the microphone if needed. Resolves to whether the app may use it. Everything here needs it. */
  async requestMicrophone(): Promise<boolean> {
    if (Platform.OS !== 'android') return false;
    const answer = await PermissionsAndroid.request('android.permission.RECORD_AUDIO');
    return answer === 'granted';
  },

  /** What the user must fix first, such as headphones or a missing permission. Undefined means ready. */
  preflight: () => call<AudioProblem | undefined>('preflight'),

  /** Tells why listening is on hold, such as a phone call, and undefined once it works again. */
  interruptions: (onChange: (problem: AudioProblem | undefined) => void, onError?: OnError) =>
    listenTo('interruptions', {}, onChange, onError),

  /**
   * Plays a text for nearby phones that listen to `messages`, and repeats it until one replies or the time is
   * over. Works while this phone is listening too. Anyone nearby can read or send texts, so use `sendToken` for
   * tickets and attendance.
   */
  send: (text: string, { onProgress, ...options }: SendOptions = {}) =>
    call<SendResult>('send', { text, ...options }, onProgress),

  /** Hears texts from nearby phones, each once. Replies to the senders by itself. */
  messages: (onText: (text: string) => void, onError?: OnError) => listenTo('messages', {}, onText, onError),

  /** Shows a ticket to a gate that runs `listen`, and waits for the answer. A broadcast is played once instead. */
  sendToken: (key: TokenKey, { onProgress }: TokenOptions = {}) => call<TicketResult>('sendToken', { key }, onProgress),

  /**
   * Stays silent until a gate that runs `admitCrowd` or `rollCall` calls this phone, and then shows the ticket.
   * Waits 2 minutes by default.
   */
  waitForCall: (key: TokenKey, { onProgress, ...options }: WaitOptions = {}) =>
    call<TicketResult>('waitForCall', { key, ...options }, onProgress),

  /**
   * Waits for a gate that runs `listenForChallenges`, 30 seconds by default, and answers with the ticket. A
   * recording of an earlier answer does not work there.
   */
  respondToChallenge: (key: TokenKey, options: { waitForMs?: number } = {}) =>
    call<TicketResult>('respondToChallenge', { key, ...options }),

  /**
   * A gate, for one person at a time. Also hears broadcasts, if `keys` holds the room's `TokenKey`. All keys must
   * have the same domain.
   */
  listen: (
    keys: NoctuleKey[],
    onEvent: (event: GateEvent) => void,
    { onError, ...options }: GateOptions & { acknowledge?: boolean; onError?: OnError } = {},
  ) => listenTo('listen', { keys, ...options }, onEvent, onError),

  /**
   * Like `listen`, but for a crowd: calls the phones in `waitForCall` one by one, so that they do not talk over
   * each other.
   */
  admitCrowd: (
    keys: NoctuleKey[],
    onEvent: (event: GateEvent) => void,
    { onError, ...options }: GateOptions & { onError?: OnError } = {},
  ) => listenTo('admitCrowd', { keys, ...options }, onEvent, onError),

  /**
   * Calls the holders of `subjectIds` one by one, for example to take attendance. Their phones must be in
   * `waitForCall`. Ends by itself. Takes about 3.5 seconds for each phone that is there.
   */
  rollCall: (
    keys: NoctuleKey[],
    subjectIds: number[],
    onEvent: (event: GateEvent) => void,
    { onError, ...options }: GateOptions & { rounds?: number; onError?: OnError } = {},
  ) => listenTo('rollCall', { keys, subjectIds, ...options }, onEvent, onError),

  /**
   * A gate that plays a new challenge each time you call `challenge()` on the result, for example when someone
   * presses a button. The phones must be in `respondToChallenge`.
   */
  listenForChallenges(
    keys: NoctuleKey[],
    onEvent: (event: GateEvent) => void,
    { onError, ...options }: GateOptions & { onError?: OnError } = {},
  ): Listening & { challenge(): Promise<void> } {
    const { id, result } = start<void>('listenForChallenges', { keys, ...options }, onEvent);
    return { ...listening(id, result, onError), challenge: () => call<void>('challenge', { listener: id }) };
  },

  /**
   * Opens the ready-made screen over your app, and resolves when it is closed. It asks for the microphone, says what
   * to do and shows how it went, so you need nothing else.
   */
  openScreen: (screen: NoctuleScreen) => call<ScreenResult>('openScreen', screen),

  /** Makes the key of one ticket. Best done on your server, because whoever has the issuer key can make them all. */
  deriveKey: (issuer: IssuerKey, subjectId: number, purpose: Purpose = 'ticket') =>
    call<TokenKey>('deriveKey', { issuer, subjectId, purpose }),

  /** Used tickets that are not uploaded yet, oldest first. Call `markSynced` once your server has them. */
  unsynced: (limit = 100) => call<Redemption[]>('unsynced', { limit }),

  /** Tells the phone that your server has stored these. */
  markSynced: (redemptions: Redemption[]) => call<void>('markSynced', { redemptions }),

  /** Forgets used tickets whose keys have ended. Resolves to how many. Gates do this by themselves now and then. */
  pruneExpired: () => call<number>('pruneExpired'),

  /**
   * Turns the microphone and speaker off. Everything that listens ends, and calls that are still running fail with
   * the code `cancelled`. Everything can be used again afterwards.
   */
  stop: () => call<void>('stop'),
};
