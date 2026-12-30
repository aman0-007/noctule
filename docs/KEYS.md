# Making keys on a server

One **issuer key** covers one event, or one route and day. It is at least 32 random bytes, and it can make every
ticket. Keep it on your server and on the organisers' phones. Each visitor's phone gets only its own **ticket key**.

```js
// Node.js, without extra packages
const { hkdfSync, randomBytes } = require('node:crypto');

const issuer = {
  domainId: 1, // Your number for the event, 0 to 65535
  secret: randomBytes(32).toString('base64'),
  validFrom: 1767225600, // Unix seconds. Gates refuse its tickets outside these times.
  validUntil: 1767312000,
};

function ticketKey(issuer, subjectId, purpose = 'ticket') {
  const scope = Buffer.alloc(8);
  scope.writeUInt16BE(issuer.domainId, 0);
  scope.writeUIntBE(subjectId, 2, 6); // Your number for the ticket or student, up to 2^48 - 1
  const info = Buffer.concat([Buffer.from(`sonic/v1/${purpose}`), scope]);
  const secret = hkdfSync('sha256', Buffer.from(issuer.secret, 'base64'), Buffer.alloc(32), info, 32);
  return {
    purpose,
    domainId: issuer.domainId,
    subjectId,
    secret: Buffer.from(secret).toString('base64'),
    validUntil: issuer.validUntil,
  };
}
```

Send the results as JSON over HTTPS. Flutter reads them with `TokenKey.fromJson` and `IssuerKey.fromJson`, and React
Native uses them as they are. In Kotlin, decode `secret` and pass it to `TokenKey` or `IssuerKey`.

To check your own version: with `domainId` 1, `subjectId` 42 and the issuer secret
`bm9jdHVsZS1leGFtcGxlLWtleS1kby1ub3QtdXNlLWl0IQ==`, the ticket secret is
`2QJigMW7k002m5DwmBhafGk9/O7Fvo4hoh9Lycx49QA=`.
