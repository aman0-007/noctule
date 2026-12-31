import 'dart:async';

import 'package:material_ui/material_ui.dart';
import 'package:noctule/noctule.dart';

void main() => runApp(const ExampleApp());

/// For this example only. In a real app the server keeps this key, and each phone gets its own ticket key.
const issuer = IssuerKey(
    domainId: 1, secret: 'bm9jdHVsZS1leGFtcGxlLWtleS1kby1ub3QtdXNlLWl0IQ==');

class ExampleApp extends StatelessWidget {
  const ExampleApp({super.key});

  @override
  Widget build(BuildContext context) => MaterialApp(
        title: 'Noctule for Flutter',
        theme: ThemeData(colorSchemeSeed: const Color(0xFFE4572E)),
        home: const HomePage(),
      );
}

class HomePage extends StatefulWidget {
  const HomePage({super.key});

  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> with WidgetsBindingObserver {
  final noctule = Noctule.instance;
  final text = TextEditingController(text: 'Hello');
  final ticket = TextEditingController(text: '42');
  final log = <String>[];

  /// What this phone is listening for, such as texts or tickets.
  StreamSubscription<Object?>? listening;
  String? listeningFor;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    noctule.stop().ignore();
    text.dispose();
    ticket.dispose();
    super.dispose();
  }

  /// Android gives an app in the background silence, so stop there.
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.paused) stopListening();
  }

  void say(String line) {
    if (mounted) setState(() => log.insert(0, line));
  }

  Future<void> run(Future<void> Function() action) async {
    try {
      if (!await noctule.requestMicrophone()) {
        return say('Allow the microphone in the app settings.');
      }
      await action();
    } on NoctuleException catch (error) {
      say(error.message);
    }
  }

  void showProgress(SendProgress progress) {
    if (progress.step == SendStep.playing) {
      say(progress.attempt == 1
          ? 'Playing…'
          : 'Trying again (${progress.attempt})');
    }
  }

  Future<void> sendText() => run(() async {
        final result = await noctule.send(text.text, onProgress: showProgress);
        say(switch (result.status) {
          SendStatus.delivered => 'Someone heard it',
          SendStatus.sent => 'Played',
          SendStatus.noReply => 'Nobody replied',
          SendStatus.channelBusy => 'Too noisy, try again',
          SendStatus.failed => result.error!.message,
        });
      });

  Future<void> showTicket() => run(() async {
        await stopListening();
        final key =
            await noctule.deriveKey(issuer, int.tryParse(ticket.text) ?? 0);
        final result = await noctule.sendToken(key, onProgress: showProgress);
        say(switch (result.status) {
          TicketStatus.verified => 'Welcome!',
          TicketStatus.alreadyUsed => 'This ticket was already used',
          TicketStatus.noAnswer => 'No gate answered',
          TicketStatus.failed => result.error!.message,
          final other => 'Not let in: ${other.name}',
        });
      });

  /// The screen that comes with the package. It needs no other code.
  Future<void> openScreen(Future<NoctuleScreen> Function() screen) =>
      run(() async {
        await stopListening();
        final result = await noctule.openScreen(await screen());
        say(result.status == ScreenStatus.checked
            ? 'Let in: ${result.subjectIds.length}'
            : 'Screen: ${result.status.name}');
      });

  Future<NoctuleScreen> ticketScreen() async => NoctuleScreen.showTicket(
      await noctule.deriveKey(issuer, int.tryParse(ticket.text) ?? 0),
      title: 'Harbour Nights',
      subtitle: 'Made with Flutter');

  Future<NoctuleScreen> gateScreen() async =>
      NoctuleScreen.checkTickets([issuer], title: 'Harbour Nights');

  Future<void> listenTo<T>(
          String name, Stream<T> stream, void Function(T) onEvent) =>
      run(() async {
        await stopListening();
        final subscription = stream.listen(
          onEvent,
          onError: (Object error) =>
              say(error is NoctuleException ? error.message : '$error'),
          onDone: () => setState(() => listening = listeningFor = null),
        );
        setState(() {
          listening = subscription;
          listeningFor = name;
        });
      });

  Future<void> stopListening() async {
    final old = listening;
    if (mounted) setState(() => listening = listeningFor = null);
    await old?.cancel();
  }

  void toggle<T>(
          String name, Stream<T> Function() stream, void Function(T) onEvent) =>
      listeningFor == name
          ? stopListening()
          : listenTo(name, stream(), onEvent);

  void onGateEvent(GateEvent event) {
    if (event.type == GateEventType.accepted) {
      say('Let in ticket ${event.subjectId}');
    }
    if (event.type == GateEventType.alreadyUsed) {
      say('Ticket ${event.subjectId} was already used');
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
        appBar: AppBar(title: const Text('Noctule for Flutter')),
        body: SafeArea(
          child: Column(
            children: [
              row(text, 'Text',
                  FilledButton(onPressed: sendText, child: const Text('Send'))),
              row(
                  ticket,
                  'Ticket number',
                  FilledButton(
                      onPressed: showTicket, child: const Text('Show ticket'))),
              SwitchListTile(
                title: const Text('Hear texts'),
                value: listeningFor == 'texts',
                onChanged: (_) => toggle(
                    'texts', noctule.messages, (text) => say('Heard: $text')),
              ),
              SwitchListTile(
                title: const Text('Check tickets'),
                value: listeningFor == 'tickets',
                onChanged: (_) => toggle(
                    'tickets', () => noctule.listen([issuer]), onGateEvent),
              ),
              ListTile(
                title: const Text('Ready-made screen'),
                trailing: Row(
                  mainAxisSize: MainAxisSize.min,
                  spacing: 8,
                  children: [
                    FilledButton(
                        onPressed: () => openScreen(ticketScreen),
                        child: const Text('Ticket')),
                    FilledButton(
                        onPressed: () => openScreen(gateScreen),
                        child: const Text('Gate')),
                  ],
                ),
              ),
              const Divider(),
              Expanded(
                child: ListView(
                  padding: const EdgeInsets.all(16),
                  children: [
                    for (final line in log)
                      Text(line, style: Theme.of(context).textTheme.bodyLarge)
                  ],
                ),
              ),
            ],
          ),
        ),
      );

  Widget row(TextEditingController controller, String label, Widget button) =>
      Padding(
        padding: const EdgeInsets.fromLTRB(16, 12, 16, 0),
        child: Row(
          spacing: 12,
          children: [
            Expanded(
                child: TextField(
                    controller: controller,
                    decoration: InputDecoration(labelText: label))),
            button,
          ],
        ),
      );
}
