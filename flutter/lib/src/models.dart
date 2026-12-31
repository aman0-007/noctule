part of '../noctule.dart';

/// Values as the Android side sends them.
typedef _Json = Map<Object?, Object?>;

/// How sound is played. Both phones must use the same one.
enum SoundProfile {
  /// Slowest, for halls that echo.
  robust,

  /// The default.
  balanced,

  /// Unreliable in rooms that echo.
  fast,

  /// For speakers that are weak at high pitches.
  narrowband,
}

/// What a key may sign.
enum Purpose {
  /// Shown by a visitor and answered by a gate.
  ticket,

  /// Played by a room to any number of phones. Nobody answers.
  broadcast,
}

/// A key that a gate accepts: an [IssuerKey] for all tickets of one event, or a single [TokenKey].
sealed class NoctuleKey {
  const NoctuleKey(
      {required this.domainId, required this.secret, this.validUntil});

  /// Your number for the event, route or room, from 0 to 65535.
  final int domainId;

  /// The secret bytes in base64. Never log it, and store it encrypted.
  final String secret;

  /// Unix time in seconds from which gates refuse it. Null means never.
  final int? validUntil;

  /// For sending or storing. Contains the secret.
  Map<String, Object?> toJson();

  @override
  String toString() => '$runtimeType(domainId: $domainId)';
}

/// The key of one ticket or one broadcast. The only kind of key that belongs on a visitor's phone.
final class TokenKey extends NoctuleKey {
  /// Usually made on your server and read with [TokenKey.fromJson].
  const TokenKey({
    required super.domainId,
    required this.subjectId,
    required super.secret,
    super.validUntil,
    this.purpose = Purpose.ticket,
  });

  /// Reads what [toJson] wrote.
  factory TokenKey.fromJson(Map<Object?, Object?> json) => TokenKey(
        domainId: _whole(json['domainId'])!,
        subjectId: _whole(json['subjectId'])!,
        secret: json['secret']! as String,
        validUntil: _whole(json['validUntil']),
        purpose: Purpose.values.byName(json['purpose'] as String? ?? 'ticket'),
      );

  /// Your number for the ticket or person, from 0 to 2^48 - 1.
  final int subjectId;

  /// What it may sign.
  final Purpose purpose;

  @override
  Map<String, Object?> toJson() => {
        'purpose': purpose.name,
        'domainId': domainId,
        'subjectId': subjectId,
        'secret': secret,
        'validUntil': validUntil,
      };
}

/// The master key of one event. It can make every ticket, so keep it on your server and on gates.
final class IssuerKey extends NoctuleKey {
  /// [secret] must hold at least 32 random bytes.
  const IssuerKey(
      {required super.domainId,
      required super.secret,
      this.validFrom,
      super.validUntil});

  /// Reads what [toJson] wrote.
  factory IssuerKey.fromJson(Map<Object?, Object?> json) => IssuerKey(
        domainId: _whole(json['domainId'])!,
        secret: json['secret']! as String,
        validFrom: _whole(json['validFrom']),
        validUntil: _whole(json['validUntil']),
      );

  /// Unix time in seconds from which gates accept it. Null means always.
  final int? validFrom;

  @override
  Map<String, Object?> toJson() => {
        'domainId': domainId,
        'secret': secret,
        'validFrom': validFrom,
        'validUntil': validUntil
      };
}

/// What a phone is doing to get a sound across.
enum SendStep {
  /// Waiting for other sounds to stop, or for a gate to call.
  waiting,

  /// Playing the sound.
  playing,

  /// Listening for an answer.
  listening,
}

/// For example to show "Trying again (2)".
final class SendProgress {
  const SendProgress._(this.step, this.attempt, this.part, this.parts);

  /// What is happening now.
  final SendStep step;

  /// 1 for the first try. Starts again for each part.
  final int attempt;

  /// From 1 to [parts]. Long texts are sent in parts.
  final int part;

  /// How many parts the text has.
  final int parts;

  @override
  String toString() =>
      'SendProgress(${step.name}, attempt $attempt, part $part of $parts)';
}

/// How a text went.
enum SendStatus {
  /// A phone heard it and replied.
  delivered,

  /// Played without asking for a reply.
  sent,

  /// Nobody replied. Someone may still have heard it.
  noReply,

  /// Other sounds kept the air busy.
  channelBusy,

  /// The microphone or speaker failed. See [SendResult.error].
  failed,
}

/// The result of sending a text.
final class SendResult {
  const SendResult._(this.status, this.error);

  /// How it went.
  final SendStatus status;

  /// Why, if [status] is [SendStatus.failed].
  final NoctuleException? error;

  @override
  String toString() => 'SendResult(${status.name})';
}

/// How a ticket went.
enum TicketStatus {
  /// The gate let it in.
  verified,

  /// A broadcast was played. Nobody answers those.
  sent,

  /// The gate has already let this ticket in.
  alreadyUsed,

  /// This phone's clock and the gate's are too far apart.
  expired,

  /// The gate refused it.
  denied,

  /// No answer. The gate may still have counted it.
  noAnswer,

  /// No gate called or challenged this phone in time.
  notCalled,

  /// Other sounds kept the air busy.
  channelBusy,

  /// The microphone or speaker failed. See [TicketResult.error].
  failed,
}

/// The result of showing a ticket.
final class TicketResult {
  const TicketResult._(this.status, this.error);

  /// How it went.
  final TicketStatus status;

  /// Why, if [status] is [TicketStatus.failed].
  final NoctuleException? error;

  @override
  String toString() => 'TicketResult(${status.name})';
}

/// What happened at a gate.
enum GateEventType {
  /// Let the holder in. Comes once for each ticket.
  accepted,

  /// A real ticket that was already used.
  alreadyUsed,

  /// A real ticket from a phone whose clock is wrong.
  expired,

  /// A real ticket that was refused.
  denied,

  /// The same sound again. Already decided, so do nothing.
  repeated,

  /// Something else was heard: another event, a forgery or a broken sound.
  ignored,

  /// Roll call: now calling this phone.
  calling,

  /// Roll call: this phone did not answer in any round.
  missing,

  /// Challenge: the challenge was played.
  challenged,

  /// Challenge: it could not be played.
  challengeFailed,

  /// The decision stands, but the answer to the phone could not be played.
  answerFailed,
}

/// Something that a gate, a roll call or a listener noticed.
final class GateEvent {
  const GateEvent._(
      this.type, this.subjectId, this.round, this.token, this.error);

  /// What happened.
  final GateEventType type;

  /// Whose ticket it is. Null if the event is not about one ticket.
  final int? subjectId;

  /// Roll call: the round, from 1.
  final int? round;

  /// The token that was heard, in base64, for a server that checks it again.
  final String? token;

  /// Why something failed.
  final NoctuleException? error;

  @override
  String toString() =>
      'GateEvent(${type.name}${subjectId == null ? '' : ', $subjectId'})';
}

/// What the ready-made screen does. Open it with [Noctule.openScreen].
///
/// The title is the name of the event or class. The subtitle is below it, for example the time and the seat.
final class NoctuleScreen {
  const NoctuleScreen._(this._arguments);

  /// On a visitor's phone: shows [key] to a phone with [NoctuleScreen.checkTickets].
  factory NoctuleScreen.showTicket(TokenKey key,
          {String title = '', String subtitle = ''}) =>
      NoctuleScreen._visitor('showTicket', key, title, subtitle);

  /// On the phone of a student or guest: waits until a phone with [NoctuleScreen.takeAttendance] calls, and
  /// answers.
  factory NoctuleScreen.showPresence(TokenKey key,
          {String title = '', String subtitle = ''}) =>
      NoctuleScreen._visitor('showPresence', key, title, subtitle);

  /// On the staff's phone: lets in one visitor after another, until it is closed.
  ///
  /// [people] are names to show for ticket numbers, if you have them. With [singleUse] a ticket is let in once on
  /// this phone.
  factory NoctuleScreen.checkTickets(List<NoctuleKey> keys,
          {String title = '',
          String subtitle = '',
          Map<int, String> people = const {},
          bool singleUse = true}) =>
      NoctuleScreen._({
        ..._staff('checkTickets', keys, title, subtitle, people),
        'singleUse': singleUse,
      });

  /// On the teacher's phone: calls everyone on the list and shows who is there. Takes about 3.5 seconds for each
  /// phone that answers.
  ///
  /// [people] are their numbers and names, in the order of the list.
  factory NoctuleScreen.takeAttendance(
          List<NoctuleKey> keys, Map<int, String> people,
          {String title = '', String subtitle = ''}) =>
      NoctuleScreen._(_staff('takeAttendance', keys, title, subtitle, people));

  factory NoctuleScreen._visitor(
          String type, TokenKey key, String title, String subtitle) =>
      NoctuleScreen._({
        'type': type,
        'key': key.toJson(),
        'title': title,
        'subtitle': subtitle
      });

  static Map<String, Object?> _staff(String type, List<NoctuleKey> keys,
          String title, String subtitle, Map<int, String> people) =>
      {
        'type': type,
        'keys': keys.map((key) => key.toJson()).toList(),
        'title': title,
        'subtitle': subtitle,
        'people': [
          for (final MapEntry(:key, :value) in people.entries)
            {'subjectId': key, 'name': value}
        ],
      };

  final Map<String, Object?> _arguments;
}

/// How it went on the ready-made screen.
enum ScreenStatus {
  /// The ticket was accepted, or the person was marked present.
  verified,

  /// The other phone has already accepted this ticket.
  alreadyUsed,

  /// This phone's clock and the other one's are too far apart.
  expired,

  /// The other phone refused it.
  denied,

  /// The user closed the screen before there was an answer. The other phone may still have counted them.
  closed,

  /// Staff: closed. See [ScreenResult.subjectIds].
  checked,
}

/// The result of [Noctule.openScreen].
final class ScreenResult {
  const ScreenResult._(this.status, this.subjectIds);

  /// How it went.
  final ScreenStatus status;

  /// Staff: who was let in or is present, each once. Otherwise empty.
  final List<int> subjectIds;

  @override
  String toString() => 'ScreenResult(${status.name}, $subjectIds)';
}

/// One use of a ticket on this phone, to upload.
final class Redemption {
  const Redemption._(
      this.domainId, this.subjectId, this.nonce, this.redeemedAt);

  /// The event.
  final int domainId;

  /// The ticket.
  final int subjectId;

  /// Tells several uses of one pass apart.
  final int nonce;

  /// Unix time in seconds.
  final int redeemedAt;

  /// For your server.
  Map<String, Object?> toJson() => {
        'domainId': domainId,
        'subjectId': subjectId,
        'nonce': nonce,
        'redeemedAt': redeemedAt
      };
}

/// Why sound cannot be used.
enum AudioProblemCode {
  /// Ask with `requestMicrophone`.
  microphonePermissionMissing,

  /// Headphones or another speaker are connected.
  audioRouteBlocked,

  /// A call or another app is using the sound.
  audioFocusLost,

  /// The media volume is off.
  speakerMuted,

  /// The sound was stopped.
  playbackStopped,

  /// A call or another app is using the microphone.
  microphoneUnavailable,

  /// The speaker did not start.
  speakerUnavailable,

  /// Something that this version of the package does not know.
  other,
}

/// A problem with the microphone or speaker that the user can usually fix.
final class AudioProblem {
  const AudioProblem._(this.code, this.advice);

  /// For translating [advice].
  final AudioProblemCode code;

  /// One plain English sentence that says what to do.
  final String advice;

  @override
  String toString() => advice;
}

/// Why a call failed.
enum NoctuleErrorCode {
  /// See [NoctuleException.problem].
  audio,

  /// Something else is using the microphone. Stop that first.
  busy,

  /// Ended by `stop` or `configure`.
  cancelled,

  /// A mistake in the calling code.
  invalidArgument,

  /// Not an Android phone.
  unsupported,

  /// Anything else.
  failed,
}

/// Thrown by all methods of `Noctule`.
final class NoctuleException implements Exception {
  /// Made by the package.
  const NoctuleException(this.code, this.message, [this.problem]);

  /// What kind of failure it is.
  final NoctuleErrorCode code;

  /// In English. For [NoctuleErrorCode.audio] it says what to do.
  final String message;

  /// Set for [NoctuleErrorCode.audio].
  final AudioProblem? problem;

  @override
  String toString() => 'NoctuleException(${code.name}): $message';
}

int? _whole(Object? value) => (value as num?)?.toInt();

T _named<T extends Enum>(List<T> values, Object? name, T other) =>
    values.firstWhere((value) => value.name == name, orElse: () => other);

SendProgress _progress(Object? value) {
  final json = value! as _Json;
  return SendProgress._(
    SendStep.values.byName(json['step']! as String),
    _whole(json['attempt'])!,
    _whole(json['part'])!,
    _whole(json['parts'])!,
  );
}

AudioProblem? _problem(Object? value) {
  final json = value as _Json?;
  if (json == null) return null;
  return AudioProblem._(
    _named(AudioProblemCode.values, json['code'], AudioProblemCode.other),
    json['advice']! as String,
  );
}

NoctuleException? _exception(Object? value) {
  final json = value as _Json?;
  if (json == null) return null;
  return NoctuleException(
    _named(NoctuleErrorCode.values, json['code'], NoctuleErrorCode.failed),
    json['message']! as String,
    _problem(json['problem']),
  );
}

SendResult _sendResult(Object? value) {
  final json = value! as _Json;
  return SendResult._(SendStatus.values.byName(json['status']! as String),
      _exception(json['error']));
}

TicketResult _ticketResult(Object? value) {
  final json = value! as _Json;
  return TicketResult._(TicketStatus.values.byName(json['status']! as String),
      _exception(json['error']));
}

ScreenResult _screenResult(Object? value) {
  final json = value! as _Json;
  return ScreenResult._(
    ScreenStatus.values.byName(json['status']! as String),
    (json['subjectIds']! as List<Object?>).map((id) => _whole(id)!).toList(),
  );
}

GateEvent _gateEvent(Object? value) {
  final json = value! as _Json;
  return GateEvent._(
    GateEventType.values.byName(json['type']! as String),
    _whole(json['subjectId']),
    _whole(json['round']),
    json['token'] as String?,
    _exception(json['error']),
  );
}

Redemption _redemption(Object? value) {
  final json = value! as _Json;
  return Redemption._(
    _whole(json['domainId'])!,
    _whole(json['subjectId'])!,
    _whole(json['nonce'])!,
    _whole(json['redeemedAt'])!,
  );
}
