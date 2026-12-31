import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:noctule/noctule.dart';
import 'package:noctule_example/main.dart';

/// The package with the real Android side. Run it with the microphone already allowed.
void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();
  final noctule = Noctule.instance;

  tearDown(noctule.stop);

  testWidgets('is ready', (_) async {
    expect(await noctule.requestMicrophone(), isTrue);
    expect((await noctule.preflight())?.advice, isNull);
  });

  testWidgets('derives the same key as a server', (_) async {
    final key = await noctule.deriveKey(issuer, 42);
    expect(key.secret, '2QJigMW7k002m5DwmBhafGk9/O7Fvo4hoh9Lycx49QA=');
  });

  testWidgets('plays a text while listening, then lets go of the microphone',
      (_) async {
    final texts = noctule.messages().listen((_) {});
    final steps = <SendStep>{};
    final result = await noctule.send('Hello',
        waitForReply: false, onProgress: (it) => steps.add(it.step));
    expect(result.status, SendStatus.sent, reason: '${result.error}');
    expect(steps, contains(SendStep.playing));

    await expectLater(
        noctule.listen([issuer]), emitsError(isA<NoctuleException>()));
    await texts.cancel();
    final gate = noctule.listen([issuer]).listen((_) {},
        onError: (Object error) => fail('$error'));
    await Future<void>.delayed(const Duration(seconds: 2));
    await gate.cancel();
  });

  testWidgets('asks nobody and gets no answer', (_) async {
    final key = await noctule.deriveKey(issuer, 42);
    final result =
        await noctule.waitForCall(key, waitFor: const Duration(seconds: 2));
    expect(result.status, TicketStatus.notCalled, reason: '${result.error}');
    expect(await noctule.unsynced(), isEmpty);
  });

  testWidgets('opens the ready-made screen, and stop closes it', (_) async {
    final key = await noctule.deriveKey(issuer, 42);
    final closed = expectLater(
        noctule.openScreen(NoctuleScreen.showTicket(key, title: 'Fest')),
        throwsA(isA<NoctuleException>()
            .having((it) => it.code, 'code', NoctuleErrorCode.cancelled)));
    await Future<void>.delayed(const Duration(seconds: 4));
    await noctule.stop();
    await closed;
    final next = await noctule.send('free again', waitForReply: false);
    expect(next.status, SendStatus.sent, reason: '${next.error}');
  });

  testWidgets('the example app sends a text', (tester) async {
    await tester.pumpWidget(const ExampleApp());
    await tester.tap(find.text('Send'));
    for (var i = 0; i < 60 && find.text('Playing…').evaluate().isEmpty; i++) {
      await tester.pump(const Duration(milliseconds: 100));
    }
    expect(find.text('Playing…'), findsOneWidget);
  });
}
