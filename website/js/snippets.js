export const snippets = [
  { name: 'Install', code: `// Kotlin, in app/build.gradle.kts
implementation("io.github.aman0-007:noctule-android:0.3.0")

// Flutter
flutter pub add noctule

// React Native
npm install react-native-noctule` },
  { name: 'Message', code: `val noctule = NoctuleClient(context) // noctule.close() when done

// One phone listens
noctule.messages().collect { text -> show(text) }

// The other one talks
when (noctule.send("Hello")) {
    SendResult.Delivered -> show("Someone heard it")
    SendResult.NoReply -> show("Nobody replied")
    SendResult.ChannelBusy -> show("Too noisy, try again")
    else -> show("Check the microphone and speaker")
}` },
  { name: 'Ready-made screen', code: `// Kotlin, in your activity
val gate = registerForActivityResult(OpenNoctuleScreen()) { result ->
    if (result == ScreenResult.Verified) show("Welcome!")
}
gate.launch(NoctuleScreen.ShowTicket(ticketKey, title = "Harbour Nights"))

// Flutter
await noctule.openScreen(NoctuleScreen.showTicket(ticketKey, title: 'Harbour Nights'));

// React Native
await Noctule.openScreen({ type: 'showTicket', key: ticketKey, title: 'Harbour Nights' });` },
  { name: 'Ticket', code: `// Visitor's phone
val result = noctule.sendToken(ticketKey)

// Gate
noctule.listen(keys = issuerKeyRing, domainId = 0x1234).collect { event ->
    if (event is ResponderEvent.Accepted) openGate()
}` },
  { name: 'Roll call', code: `// Every student's phone
val result = noctule.waitForCall(passKey)

// Teacher
noctule.rollCall(issuerKeyRing, domainId = 0x1234, subjectIds = classList).collect { event ->
    when (event) {
        is RollCallEvent.Calling -> show("Calling \${event.subjectId}")
        is RollCallEvent.Answered -> if (event.status == AckStatus.VERIFIED) markPresent(event.subjectId)
        is RollCallEvent.Missing -> markAbsent(event.subjectId)
    }
}` },
  { name: 'Crowd', code: `// Every visitor's phone waits quietly for its turn
val result = noctule.waitForCall(ticketKey)

// Gate: lets in whoever is waiting, one by one
noctule.admitCrowd(issuerKeyRing, domainId = 0x1234).collect { event -> /* like listen */ }` },
];
