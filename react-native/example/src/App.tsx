import { useEffect, useRef, useState } from 'react';
import { AppState, Button, ScrollView, StyleSheet, Switch, Text, TextInput, View } from 'react-native';
import { Noctule, NoctuleError, type GateEvent, type Listening, type SendProgress } from 'react-native-noctule';

/** For this example only. In a real app the server keeps this key, and each phone gets its own ticket key. */
const issuer = { domainId: 1, secret: 'bm9jdHVsZS1leGFtcGxlLWtleS1kby1ub3QtdXNlLWl0IQ==' };

type Mode = 'texts' | 'tickets';

const textResults = {
  delivered: 'Someone heard it',
  sent: 'Played',
  noReply: 'Nobody replied',
  channelBusy: 'Too noisy, try again',
};

export default function App() {
  const [text, setText] = useState('Hello');
  const [ticket, setTicket] = useState('42');
  const [mode, setMode] = useState<Mode>();
  const [log, setLog] = useState<string[]>([]);
  const listening = useRef<Listening>(undefined);

  const say = (line: string) => setLog((lines) => [line, ...lines]);
  const sayError = (error: unknown) => say(error instanceof NoctuleError ? error.message : String(error));

  function stopListening() {
    listening.current?.stop();
    listening.current = undefined;
    setMode(undefined);
  }

  useEffect(() => {
    // Android gives an app in the background silence, so stop there.
    const state = AppState.addEventListener('change', (next) => next === 'background' && stopListening());
    return () => {
      state.remove();
      listening.current?.stop();
      Noctule.stop().catch(() => {});
    };
  }, []);

  async function run(action: () => Promise<void> | void) {
    try {
      if (!(await Noctule.requestMicrophone())) return say('Allow the microphone in the app settings.');
      await action();
    } catch (error) {
      sayError(error);
    }
  }

  function onProgress({ step, attempt }: SendProgress) {
    if (step === 'playing') say(attempt === 1 ? 'Playing…' : `Trying again (${attempt})`);
  }

  const sendText = () =>
    run(async () => {
      const { status, error } = await Noctule.send(text, { onProgress });
      say(status === 'failed' ? error!.message : textResults[status]);
    });

  const showTicket = () =>
    run(async () => {
      stopListening();
      const key = await Noctule.deriveKey(issuer, Number(ticket));
      const { status, error } = await Noctule.sendToken(key, { onProgress });
      if (status === 'verified') say('Welcome!');
      else if (status === 'alreadyUsed') say('This ticket was already used');
      else if (status === 'noAnswer') say('No gate answered');
      else say(error?.message ?? `Not let in: ${status}`);
    });

  /** The screen that comes with the package. It needs no other code. */
  const openScreen = (type: 'showTicket' | 'checkTickets') =>
    run(async () => {
      stopListening();
      const header = { title: 'Harbour Nights', subtitle: 'Made with React Native' };
      const { status, subjectIds } = await Noctule.openScreen(
        type === 'showTicket'
          ? { type, key: await Noctule.deriveKey(issuer, Number(ticket)), ...header }
          : { type, keys: [issuer], ...header },
      );
      say(status === 'checked' ? `Let in: ${subjectIds.length}` : `Screen: ${status}`);
    });

  function onGateEvent({ type, subjectId }: GateEvent) {
    if (type === 'accepted') say(`Let in ticket ${subjectId}`);
    if (type === 'alreadyUsed') say(`Ticket ${subjectId} was already used`);
  }

  function listenFor(next: Mode, on: boolean) {
    stopListening();
    if (!on) return;
    void run(() => {
      setMode(next);
      const onError = (error: NoctuleError) => {
        setMode(undefined);
        sayError(error);
      };
      listening.current =
        next === 'texts'
          ? Noctule.messages((heard) => say(`Heard: ${heard}`), onError)
          : Noctule.listen([issuer], onGateEvent, { onError });
    });
  }

  return (
    <View style={styles.screen}>
      <Text style={styles.title}>Noctule for React Native</Text>
      <View style={styles.row}>
        <TextInput style={styles.input} value={text} onChangeText={setText} accessibilityLabel="Text" />
        <Button title="Send" onPress={sendText} />
      </View>
      <View style={styles.row}>
        <TextInput
          style={styles.input}
          value={ticket}
          onChangeText={setTicket}
          keyboardType="number-pad"
          accessibilityLabel="Ticket number"
        />
        <Button title="Show ticket" onPress={showTicket} />
      </View>
      <View style={styles.row}>
        <Text style={styles.label}>Hear texts</Text>
        <Switch value={mode === 'texts'} onValueChange={(on) => listenFor('texts', on)} />
      </View>
      <View style={styles.row}>
        <Text style={styles.label}>Check tickets</Text>
        <Switch value={mode === 'tickets'} onValueChange={(on) => listenFor('tickets', on)} />
      </View>
      <View style={styles.row}>
        <Text style={styles.label}>Ready-made screen</Text>
        <Button title="Ticket" onPress={() => openScreen('showTicket')} />
        <Button title="Gate" onPress={() => openScreen('checkTickets')} />
      </View>
      <ScrollView style={styles.log}>
        {log.map((line, index) => (
          <Text key={log.length - index} style={styles.line}>
            {line}
          </Text>
        ))}
      </ScrollView>
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, paddingTop: 56, paddingHorizontal: 16, gap: 12, backgroundColor: '#fff' },
  title: { fontSize: 22, fontWeight: '600', color: '#222' },
  row: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  input: { flex: 1, borderBottomWidth: 1, borderColor: '#999', fontSize: 16, padding: 8, color: '#222' },
  label: { flex: 1, fontSize: 16, color: '#222' },
  log: { flex: 1, borderTopWidth: 1, borderColor: '#ddd' },
  line: { fontSize: 16, paddingVertical: 4, color: '#222' },
});
