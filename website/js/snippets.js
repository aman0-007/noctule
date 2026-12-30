export const snippets = [
  { name: 'Install', code: `// settings.gradle.kts, inside dependencyResolutionManagement { repositories { ... } }
maven { url = uri("https://jitpack.io") }

// app/build.gradle.kts
implementation("com.github.aman0-007.noctule:noctule-android:d8b3b0e372")` },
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
