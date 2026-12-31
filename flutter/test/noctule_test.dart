import 'dart:async';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:noctule/noctule.dart';

/// Plays the part of the Android side.
class FakeAndroid {
  static const channel = MethodChannel('noctule');

  final calls = <({int id, String method, Map<Object?, Object?> arguments})>[];
  final cancelled = <Object?>[];
  bool refuseSettings = false;

  TestDefaultBinaryMessenger get _messenger =>
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  void attach() => _messenger.setMockMethodCallHandler(channel, (call) async {
        switch (call.method) {
          case 'start':
            final started = call.arguments as Map<Object?, Object?>;
            final id = started['id']! as int;
            final method = started['method']! as String;
            calls.add((
              id: id,
              method: method,
              arguments: started['arguments']! as Map<Object?, Object?>
            ));
            if (method == 'configure') {
              unawaited(refuseSettings
                  ? emit(
                      id, 'error', {'code': 'invalidArgument', 'message': 'no'})
                  : emit(id, 'done'));
            }
          case 'cancel':
            cancelled.add(call.arguments);
          case 'requestMicrophone':
            return true;
        }
        return null;
      });

  void detach() => _messenger.setMockMethodCallHandler(channel, null);

  Future<void> emit(int id, String type, [Object? value]) =>
      _messenger.handlePlatformMessage(
        'noctule',
        const StandardMethodCodec().encodeMethodCall(
            MethodCall('event', {'id': id, 'type': type, 'value': value})),
        (_) {},
      );

  Future<int> started(String method) async {
    await pumpEventQueue();
    return calls.lastWhere((call) => call.method == method).id;
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final android = FakeAndroid();
  final noctule = Noctule.instance;
  const issuer = IssuerKey(domainId: 7, secret: 'c2VjcmV0');
  const key = TokenKey(
      domainId: 7,
      subjectId: 281474976710655,
      secret: 'c2VjcmV0',
      validUntil: 99);

  setUp(() {
    android.calls.clear();
    android.cancelled.clear();
    android.attach();
  });

  Matcher fails(NoctuleErrorCode code) =>
      throwsA(isA<NoctuleException>().having((it) => it.code, 'code', code));

  test('the first call ends whatever a hot restart left behind', () async {
    unawaited(noctule.stop());
    await pumpEventQueue();
    expect(android.calls.map((call) => call.method), ['configure', 'stop']);
  });

  test('a text reports progress and its result', () async {
    final steps = <String>[];
    final sending = noctule.send('hi',
        onProgress: (it) => steps.add('${it.step.name} ${it.attempt}'));
    final id = await android.started('send');
    expect(android.calls.last.arguments,
        {'text': 'hi', 'waitForReply': true, 'tryForMs': 20000});
    await android.emit(
        id, 'value', {'step': 'playing', 'attempt': 2, 'part': 1, 'parts': 1});
    await android.emit(id, 'done', {'status': 'delivered', 'error': null});
    expect((await sending).status, SendStatus.delivered);
    expect(steps, ['playing 2']);
  });

  test('an audio failure says what to do', () async {
    final sending = noctule.sendToken(key);
    final id = await android.started('sendToken');
    await android.emit(id, 'done', {
      'status': 'failed',
      'error': {
        'code': 'audio',
        'message': 'Turn it up.',
        'problem': {'code': 'speakerMuted', 'advice': 'Turn it up.'},
      },
    });
    final result = await sending;
    expect(result.status, TicketStatus.failed);
    expect(result.error?.problem?.code, AudioProblemCode.speakerMuted);
  });

  test('cancelling a subscription turns the microphone off', () async {
    final heard = <String>[];
    final subscription = noctule.messages().listen(heard.add);
    final id = await android.started('messages');
    await android.emit(id, 'value', 'one');
    await pumpEventQueue();
    await subscription.cancel();
    await android.emit(id, 'value', 'late');
    await android.emit(id, 'error', {'code': 'cancelled', 'message': ''});
    expect(heard, ['one']);
    expect(android.cancelled, [id]);
  });

  test('a stream that is cancelled at once never starts', () async {
    await noctule.messages().listen((_) {}).cancel();
    await pumpEventQueue();
    expect(android.calls.where((call) => call.method == 'messages').length,
        android.cancelled.length);
  });

  test('stop ends streams quietly and fails calls', () async {
    final listening = noctule.messages().toList();
    final sending = noctule.send('hi');
    final sendingFails =
        expectLater(sending, fails(NoctuleErrorCode.cancelled));
    for (final method in ['messages', 'send']) {
      await android.emit(await android.started(method), 'error',
          {'code': 'cancelled', 'message': ''});
    }
    expect(await listening, isEmpty);
    await sendingFails;
  });

  test('a stream passes on real errors', () async {
    final listening = expectLater(noctule.messages(),
        emitsInOrder([emitsError(isA<NoctuleException>()), emitsDone]));
    await android.emit(await android.started('messages'), 'error',
        {'code': 'busy', 'message': 'busy'});
    await listening;
  });

  test('gates get keys and report who came', () async {
    final events = noctule.rollCall([issuer], [1, 2]).toList();
    final id = await android.started('rollCall');
    final arguments = android.calls.last.arguments;
    expect(arguments['subjectIds'], [1, 2]);
    expect((arguments['keys']! as List<Object?>).single, issuer.toJson());
    await android
        .emit(id, 'value', {'type': 'calling', 'subjectId': 1, 'round': 1});
    await android.emit(
        id, 'value', {'type': 'accepted', 'subjectId': 1, 'token': 'dG9r'});
    await android.emit(id, 'value', {'type': 'missing', 'subjectId': 2});
    await android.emit(id, 'done');
    expect((await events).map((it) => '${it.type.name} ${it.subjectId}'),
        ['calling 1', 'accepted 1', 'missing 2']);
  });

  test('each trigger asks for one challenge, until the gate closes', () async {
    final button = StreamController<void>.broadcast();
    final gate =
        noctule.listenForChallenges([issuer], button.stream).listen((_) {});
    final id = await android.started('listenForChallenges');
    button.add(null);
    await pumpEventQueue();
    expect(android.calls.last.arguments, {'listener': id});
    await gate.cancel();
    expect(button.hasListener, isFalse);
  });

  test('keys survive JSON and hide their secret', () {
    final copy = TokenKey.fromJson(key.toJson());
    expect(copy.toJson(), key.toJson());
    expect(IssuerKey.fromJson(issuer.toJson()).toJson(), issuer.toJson());
    expect('$key $issuer', isNot(contains('c2VjcmV0')));
  });

  test('refused settings do not break later calls', () async {
    android.refuseSettings = true;
    await expectLater(noctule.configure(channel: 70000),
        fails(NoctuleErrorCode.invalidArgument));
    android.refuseSettings = false;
    final ready = noctule.preflight();
    await android.emit(await android.started('preflight'), 'done');
    expect(await ready, isNull);
  });

  test('other systems get a clear error', () async {
    android.detach();
    await expectLater(noctule.send('hi'), fails(NoctuleErrorCode.unsupported));
    await expectLater(
        noctule.requestMicrophone(), fails(NoctuleErrorCode.unsupported));
    await expectLater(noctule.messages(), emitsError(isA<NoctuleException>()));
  });

  test('the ready-made screen gets everything it needs and returns the result',
      () async {
    final showing = noctule.openScreen(
        NoctuleScreen.showTicket(key, title: 'Fest', subtitle: 'Gate 3'));
    final id = await android.started('openScreen');
    expect(android.calls.last.arguments, {
      'type': 'showTicket',
      'key': key.toJson(),
      'title': 'Fest',
      'subtitle': 'Gate 3',
    });
    await android.emit(id, 'done', {'status': 'alreadyUsed', 'subjectIds': []});
    expect((await showing).status, ScreenStatus.alreadyUsed);

    final calling = noctule.openScreen(NoctuleScreen.takeAttendance(
        [issuer], {281474976710655: 'Asha', 2: ''}));
    final callId = await android.started('openScreen');
    expect(android.calls.last.arguments['people'], [
      {'subjectId': 281474976710655, 'name': 'Asha'},
      {'subjectId': 2, 'name': ''},
    ]);
    await android.emit(callId, 'done', {
      'status': 'checked',
      'subjectIds': [2]
    });
    final result = await calling;
    expect(result.status, ScreenStatus.checked);
    expect(result.subjectIds, [2]);
  });
}
