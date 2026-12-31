part of '../noctule.dart';

/// Sends and hears near-ultrasonic sound. Get it with [instance].
///
/// The microphone and speaker do one thing at a time: apart from [send] while listening to [messages], end one
/// call before starting the next, or it fails with [NoctuleErrorCode.busy]. Cancelling the subscription of a
/// stream turns the microphone off, and [stop] ends everything.
///
/// Listen only while your screen is visible. In the background, Android gives apps silence.
final class Noctule {
  Noctule._();

  /// The phone has one microphone, so there is one of these.
  static final Noctule instance = Noctule._();

  /// The longest text that [send] accepts, in bytes of UTF-8: 280 English letters, or about 90 Hindi ones.
  static const maxTextBytes = 280;

  final _calls = _Calls();

  /// Completes once the settings are in place. Also ends what ran before a hot restart.
  Future<void>? _configured;

  /// Changes the settings. Optional. Ends whatever is running.
  ///
  /// Phones hear only texts on their own [channel], from 0 to 65535, and all of them must use the same [profile].
  /// [volume] is the media volume to raise to while playing, from 0 to 1. With [keepUntilSynced], used tickets
  /// are kept until [markSynced], so set it only if you upload them.
  Future<void> configure({
    int channel = 0,
    double volume = 0.8,
    SoundProfile profile = SoundProfile.balanced,
    bool keepUntilSynced = false,
  }) {
    final (_, result) = _calls.start(
        'configure',
        {
          'channel': channel,
          'volume': volume,
          'profile': profile.name,
          'keepUntilSynced': keepUntilSynced,
        },
        (_) {});
    // Later calls work with the old settings if these are refused.
    _configured = result.then<void>((_) {}, onError: (_) {});
    return result;
  }

  /// Asks for the microphone if needed. Returns whether the app may use it. Everything here needs it.
  Future<bool> requestMicrophone() => _calls.requestMicrophone();

  /// What the user must fix first, such as headphones or a missing permission. Null means ready.
  Future<AudioProblem?> preflight() async => _problem(await _call('preflight'));

  /// Why listening is on hold, or null once it works again. For example during a phone call.
  Stream<AudioProblem?> interruptions() =>
      _stream('interruptions', const {}, _problem);

  /// Plays [text] for nearby phones that listen to [messages], and repeats it until one replies or [tryFor] is
  /// over. Works while this phone is listening too.
  ///
  /// Anyone nearby can read or send texts. For tickets and attendance use [sendToken].
  ///
  /// Pass false for [waitForReply] when many phones listen, because their replies would drown each other out.
  /// [tryFor] counts for each part of a long text.
  Future<SendResult> send(
    String text, {
    bool waitForReply = true,
    Duration tryFor = const Duration(seconds: 20),
    void Function(SendProgress progress)? onProgress,
  }) async =>
      _sendResult(await _call(
        'send',
        {
          'text': text,
          'waitForReply': waitForReply,
          'tryForMs': tryFor.inMilliseconds
        },
        onProgress,
      ));

  /// Texts from nearby phones, each once. Replies to the senders by itself.
  Stream<String> messages() =>
      _stream('messages', const {}, (value) => value! as String);

  /// Shows a ticket to a gate that runs [listen], and waits for the answer. A key for [Purpose.broadcast] is
  /// played once instead.
  Future<TicketResult> sendToken(TokenKey key,
          {void Function(SendProgress progress)? onProgress}) async =>
      _ticketResult(
          await _call('sendToken', {'key': key.toJson()}, onProgress));

  /// Stays silent until a gate that runs [admitCrowd] or [rollCall] calls this phone, and then shows the ticket.
  Future<TicketResult> waitForCall(
    TokenKey key, {
    Duration waitFor = const Duration(minutes: 2),
    void Function(SendProgress progress)? onProgress,
  }) async =>
      _ticketResult(
        await _call(
            'waitForCall',
            {'key': key.toJson(), 'waitForMs': waitFor.inMilliseconds},
            onProgress),
      );

  /// Waits for a gate that runs [listenForChallenges], and answers with the ticket. A recording of an earlier
  /// answer does not work there.
  Future<TicketResult> respondToChallenge(TokenKey key,
          {Duration waitFor = const Duration(seconds: 30)}) async =>
      _ticketResult(await _call('respondToChallenge',
          {'key': key.toJson(), 'waitForMs': waitFor.inMilliseconds}));

  /// A gate, for one person at a time. Also hears broadcasts, if [keys] holds the room's [TokenKey].
  ///
  /// All [keys] must have the same domain. With [singleUse] a ticket is let in once on this phone. Without it, the
  /// holder may come back. [purpose] and [acknowledge] follow from the keys.
  Stream<GateEvent> listen(
    List<NoctuleKey> keys, {
    bool singleUse = true,
    Purpose? purpose,
    bool? acknowledge,
  }) =>
      _stream(
          'listen',
          {..._gate(keys, singleUse, purpose), 'acknowledge': acknowledge},
          _gateEvent);

  /// Like [listen], but for a crowd: calls the phones in [waitForCall] one by one, so that they do not talk over
  /// each other.
  Stream<GateEvent> admitCrowd(List<NoctuleKey> keys,
          {bool singleUse = true, Purpose? purpose}) =>
      _stream('admitCrowd', _gate(keys, singleUse, purpose), _gateEvent);

  /// Calls the holders of [subjectIds] one by one, for example to take attendance. Their phones must be in
  /// [waitForCall]. Ends by itself. Takes about 3.5 seconds for each phone that is there.
  Stream<GateEvent> rollCall(
    List<NoctuleKey> keys,
    Iterable<int> subjectIds, {
    int rounds = 3,
    bool singleUse = true,
    Purpose? purpose,
  }) =>
      _stream(
        'rollCall',
        {
          ..._gate(keys, singleUse, purpose),
          'subjectIds': subjectIds.toList(),
          'rounds': rounds
        },
        _gateEvent,
      );

  /// A gate that plays a new challenge each time [triggers] emits, for example when someone presses a button.
  /// The phones must be in [respondToChallenge].
  Stream<GateEvent> listenForChallenges(
    List<NoctuleKey> keys,
    Stream<void> triggers, {
    bool singleUse = true,
    Purpose? purpose,
  }) =>
      _stream(
          'listenForChallenges', _gate(keys, singleUse, purpose), _gateEvent,
          triggers: triggers);

  /// Opens the ready-made screen over your app, and completes when it is closed.
  ///
  /// It asks for the microphone, says what to do and shows how it went, so you need nothing else:
  ///
  /// ```dart
  /// final result = await Noctule.instance
  ///     .openScreen(NoctuleScreen.showTicket(ticket, title: 'Harbour Nights'));
  /// if (result.status == ScreenStatus.verified) print('Welcome!');
  /// ```
  Future<ScreenResult> openScreen(NoctuleScreen screen) async =>
      _screenResult(await _call('openScreen', screen._arguments));

  /// Makes the key of one ticket. Best done on your server, because whoever has [issuer] can make every ticket.
  Future<TokenKey> deriveKey(IssuerKey issuer, int subjectId,
          {Purpose purpose = Purpose.ticket}) async =>
      TokenKey.fromJson(await _call('deriveKey', {
        'issuer': issuer.toJson(),
        'subjectId': subjectId,
        'purpose': purpose.name,
      }) as _Json);

  /// Used tickets that are not uploaded yet, oldest first. Call [markSynced] once your server has them.
  Future<List<Redemption>> unsynced({int limit = 100}) async =>
      (await _call('unsynced', {'limit': limit}) as List<Object?>)
          .map(_redemption)
          .toList();

  /// Tells the phone that your server has stored these.
  Future<void> markSynced(List<Redemption> redemptions) => _call('markSynced',
      {'redemptions': redemptions.map((it) => it.toJson()).toList()});

  /// Forgets used tickets whose keys have ended, and returns how many. Gates do this by themselves now and then.
  Future<int> pruneExpired() async => await _call('pruneExpired') as int;

  /// Turns the microphone and speaker off. Streams end, and calls that are still running fail with
  /// [NoctuleErrorCode.cancelled]. Everything can be used again afterwards.
  Future<void> stop() => _call('stop');

  Map<String, Object?> _gate(
          List<NoctuleKey> keys, bool singleUse, Purpose? purpose) =>
      {
        'keys': keys.map((key) => key.toJson()).toList(),
        'singleUse': singleUse,
        'purpose': purpose?.name,
      };

  Future<Object?> _call(
    String method, [
    Map<String, Object?> arguments = const {},
    void Function(SendProgress)? onProgress,
  ]) async {
    await (_configured ??= configure());
    final (_, result) = _calls.start(
        method, arguments, (value) => onProgress?.call(_progress(value)));
    return result;
  }

  /// Starts [method] when the stream gets its listener, and cancels it with the subscription.
  Stream<T> _stream<T>(
    String method,
    Map<String, Object?> arguments,
    T Function(Object?) read, {
    Stream<void>? triggers,
  }) {
    late final StreamController<T> events;
    StreamSubscription<void>? triggering;
    int? id;

    Future<void> run() async {
      try {
        await (_configured ??= configure());
        if (!events.hasListener) return; // Cancelled meanwhile.
        final (started, result) =
            _calls.start(method, arguments, (value) => events.add(read(value)));
        id = started;
        triggering = triggers?.listen(
            (_) => _calls.start('challenge', {'listener': started}, (_) {}));
        await result;
      } on NoctuleException catch (error, trace) {
        if (error.code != NoctuleErrorCode.cancelled) {
          events.addError(error, trace);
        }
      } finally {
        await triggering?.cancel();
        unawaited(events.close());
      }
    }

    events = StreamController<T>(
      onListen: run,
      onCancel: () async {
        await triggering?.cancel();
        if (id case final started?) await _calls.cancel(started);
      },
    );
    return events.stream;
  }
}
