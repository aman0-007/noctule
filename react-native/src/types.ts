/** How sound is played. Both phones must use the same one. `robust` is slowest, for halls that echo. */
export type SoundProfile = 'robust' | 'balanced' | 'fast' | 'narrowband';

/** A `ticket` is shown by a visitor. A `broadcast` is played by a room to any number of phones. */
export type Purpose = 'ticket' | 'broadcast';

export type Settings = {
  /** Phones hear only texts on their own channel, from 0 to 65535. Default 0. */
  channel?: number;
  /** The media volume to raise to while playing, from 0 to 1. Default 0.8. */
  volume?: number;
  /** Default `balanced`. */
  profile?: SoundProfile;
  /** Keep used tickets until `markSynced`. Set it only if you upload them. */
  keepUntilSynced?: boolean;
};

/** The key of one ticket or one broadcast. The only kind of key that belongs on a visitor's phone. */
export type TokenKey = {
  /** Your number for the event, route or room, from 0 to 65535. */
  domainId: number;
  /** Your number for the ticket or person, from 0 to 2^48 - 1. */
  subjectId: number;
  /** 32 bytes in base64. Never log it, and store it encrypted. */
  secret: string;
  /** Unix time in seconds from which gates refuse it. */
  validUntil?: number | null;
  /** Default `ticket`. */
  purpose?: Purpose;
};

/** The master key of one event. It can make every ticket, so keep it on your server and on gates. */
export type IssuerKey = {
  domainId: number;
  /** At least 32 random bytes in base64. */
  secret: string;
  /** Unix time in seconds from which gates accept it. */
  validFrom?: number | null;
  /** Unix time in seconds from which gates refuse it. */
  validUntil?: number | null;
  /** Only a `TokenKey` has one. */
  subjectId?: never;
};

export type NoctuleKey = IssuerKey | TokenKey;

export type AudioProblem = {
  /** For translating `advice`. */
  code:
    | 'microphonePermissionMissing'
    | 'audioRouteBlocked'
    | 'audioFocusLost'
    | 'speakerMuted'
    | 'playbackStopped'
    | 'microphoneUnavailable'
    | 'speakerUnavailable';
  /** One plain English sentence that tells the user what to do. */
  advice: string;
};

export type SendProgress = {
  step: 'waiting' | 'playing' | 'listening';
  /** 1 for the first try. Starts again for each part. */
  attempt: number;
  /** From 1 to `parts`. Long texts are sent in parts. */
  part: number;
  parts: number;
};

export type SendOptions = {
  /** Pass false when many phones listen, because their replies would drown each other out. */
  waitForReply?: boolean;
  /** How long to keep trying, for each part of a long text. Default 20 seconds. */
  tryForMs?: number;
  onProgress?: (progress: SendProgress) => void;
};

export type TokenOptions = { onProgress?: (progress: SendProgress) => void };

export type WaitOptions = TokenOptions & {
  /** How long to wait for a gate. */
  waitForMs?: number;
};

export type GateOptions = {
  /** Let each ticket in once on this phone. Default true. With false, the holder may come back. */
  singleUse?: boolean;
  /** Follows from the keys if left out. */
  purpose?: Purpose;
};

export type GateEvent = {
  /**
   * - `accepted`: let the holder in. Comes once for each ticket.
   * - `alreadyUsed`, `expired` (a clock is wrong), `denied`: a real ticket, but do not let it in.
   * - `repeated`: the same sound again. Already decided, so do nothing.
   * - `ignored`: something else was heard, such as a forgery or another event's ticket.
   * - `calling`, `missing`: roll call only.
   * - `challenged`, `challengeFailed`: challenges only.
   * - `answerFailed`: the decision stands, but the answer to the phone could not be played.
   */
  type:
    | 'accepted'
    | 'alreadyUsed'
    | 'expired'
    | 'denied'
    | 'repeated'
    | 'ignored'
    | 'calling'
    | 'missing'
    | 'challenged'
    | 'challengeFailed'
    | 'answerFailed';
  /** Whose ticket it is, if the event is about one. */
  subjectId?: number;
  /** Roll call: the round, from 1. */
  round?: number;
  /** The token that was heard, in base64, for a server that checks it again. */
  token?: string;
  error?: ErrorValue;
};

/** One use of a ticket on this phone, to upload. */
export type Redemption = {
  domainId: number;
  subjectId: number;
  /** Tells several uses of one pass apart. */
  nonce: number;
  /** Unix time in seconds. */
  redeemedAt: number;
};

export type ErrorCode =
  /** See `problem`. */
  | 'audio'
  /** Something else is using the microphone. Stop that first. */
  | 'busy'
  /** Ended by `stop` or `configure`. */
  | 'cancelled'
  /** A mistake in the calling code. */
  | 'invalidArgument'
  /** Not an Android phone. */
  | 'unsupported'
  | 'failed';

export type ErrorValue = {
  code: ErrorCode;
  /** In English. For `audio` it says what to do. */
  message: string;
  problem?: AudioProblem;
};

export type SendResult = {
  /**
   * - `delivered`: a phone heard it and replied.
   * - `sent`: played without asking for a reply.
   * - `noReply`: someone may still have heard it.
   * - `channelBusy`: other sounds kept the air busy.
   * - `failed`: see `error`.
   */
  status: 'delivered' | 'sent' | 'noReply' | 'channelBusy' | 'failed';
  error?: ErrorValue;
};

export type TicketResult = {
  /**
   * - `verified`: the gate let it in.
   * - `sent`: a broadcast was played. Nobody answers those.
   * - `alreadyUsed`, `denied`: refused.
   * - `expired`: this phone's clock and the gate's are too far apart.
   * - `noAnswer`: the gate may still have counted it.
   * - `notCalled`: no gate called or challenged this phone in time.
   * - `channelBusy`: other sounds kept the air busy.
   * - `failed`: see `error`.
   */
  status:
    | 'verified'
    | 'sent'
    | 'alreadyUsed'
    | 'expired'
    | 'denied'
    | 'noAnswer'
    | 'notCalled'
    | 'channelBusy'
    | 'failed';
  error?: ErrorValue;
};

/** The name of the event or class, and what is below it, for example the time and the seat. */
type ScreenHeader = { title?: string; subtitle?: string };

/** Your number for a ticket or person, and the name to show. */
export type Person = { subjectId: number; name: string };

/**
 * What the ready-made screen does:
 * - `showTicket`: on a visitor's phone, shows the ticket to a phone with `checkTickets`.
 * - `showPresence`: on the phone of a student or guest, waits until a phone with `takeAttendance` calls, and answers.
 * - `checkTickets`: on the staff's phone, lets in one visitor after another until it is closed. `people` are names to
 *   show, if you have them. With `singleUse`, the default, a ticket is let in once on this phone.
 * - `takeAttendance`: on the teacher's phone, calls everyone on the list and shows who is there. Takes about 3.5
 *   seconds for each phone that answers.
 */
export type NoctuleScreen = ScreenHeader &
  (
    | { type: 'showTicket' | 'showPresence'; key: TokenKey }
    | { type: 'checkTickets'; keys: NoctuleKey[]; people?: Person[]; singleUse?: boolean }
    | { type: 'takeAttendance'; keys: NoctuleKey[]; people: Person[] }
  );

export type ScreenResult = {
  /**
   * - `verified`: the ticket was accepted, or the person was marked present.
   * - `alreadyUsed`, `denied`: refused.
   * - `expired`: this phone's clock and the other one's are too far apart.
   * - `closed`: the user closed the screen before there was an answer. They may still have been counted.
   * - `checked`: staff. See `subjectIds`.
   */
  status: 'verified' | 'alreadyUsed' | 'expired' | 'denied' | 'closed' | 'checked';
  /** Staff: who was let in or is present, each once. Otherwise empty. */
  subjectIds: number[];
};

export class NoctuleError extends Error {
  readonly code: ErrorCode;
  /** Set for `audio`. */
  readonly problem?: AudioProblem;

  constructor({ code, message, problem }: ErrorValue) {
    super(message);
    this.name = 'NoctuleError';
    this.code = code;
    this.problem = problem;
  }
}

/** Something that goes on until it ends, fails or is stopped. */
export type Listening = {
  /** Turns the microphone off. */
  stop(): void;
  /** Resolves when it ended or was stopped. Rejects only if there was no `onError`. */
  readonly ended: Promise<void>;
};
