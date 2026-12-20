# Install guide: security events to your SIEM (syslog)

The app sends security events to your SIEM or log collector as RFC 5424 syslog messages: over TLS (RFC 5425, the
default), or on premises only over plain TCP (RFC 6587) or UDP (RFC 5426). Splunk, Elastic, QRadar, Sentinel,
ArcSight, Graylog and rsyslog all take this format.

**What a message holds:** the event's name, its severity, a fixed text, and values that are only IDs, codes,
counts, fixed choices and times. Never document content, field values, secrets, tokens, or names or e-mail
addresses of people: a person is an opaque ID, which you map to a person with the app's own export when you need
to.

## 1. Settings

The installation's rules come from `platform.outbound.*` (docs/install/integration.md section 1):
`platform.outbound.installation` is required, internal collectors need
`platform.outbound.allow-internal-addresses=true`, and a collector certificate signed by your own certificate
authority needs `platform.outbound.private-ca-file`.

| Setting | Default | Meaning |
|---|---|---|
| `platform.syslog.enabled` | `false` | Turns syslog out on. |
| `platform.syslog.app-name` | none, required | APP-NAME in every message: printable ASCII, no spaces, at most 48. |
| `platform.syslog.hostname` | this machine's name | HOSTNAME in every message. |
| `platform.syslog.facility` | `local0` | The syslog facility (`kern` … `local7`). |
| `platform.syslog.sd-id` | `platform@32473` | The structured-data ID of the event's values, `name@number`. Set your own enterprise number if your SIEM's rules expect one. |
| `platform.syslog.destinations.<name>.host` | none, required | The collector's host name or address. The TLS name check is on this name. |
| `…<name>.port` | 6514 TLS, 601 TCP, 514 UDP | |
| `…<name>.transport` | `TLS` | `TLS`, `TCP` or `UDP`. |
| `…<name>.allow-plain` | `false` | Needed for `TCP` and `UDP`. Never allowed on the hosted service. |
| `…<name>.framing` | `OCTET_COUNTING` | `LF` for old collectors, over `TCP` only. |
| `…<name>.client-certificate.keystore` | none | A PKCS#12 or JKS file, for collectors that require a client certificate (TLS only). |
| `…<name>.client-certificate.password-secret` | none | The keystore password's name in the secret store (read through the app's secret store, never in the config). |
| `…<name>.client-certificate.alias` | the only key entry | The entry to present. |
| `…<name>.buffer.events` | 10000 | How many events wait while the collector is slow or down (100 to 1 000 000). |
| `…<name>.connect-timeout` / `write-timeout` / `drain-on-stop` | 5 s / 10 s / 5 s | |
| `…<name>.reconnect-min` / `reconnect-max` | 1 s / 60 s | The wait after a failed connect doubles from min to max. |
| `…<name>.required` | `false` | `true`: the app does not start, and is not ready, while this collector is down. |
| `platform.syslog.send.check-changes` | `false` | Also send each change of a dependency check (name, group, code). Licence state changes come through the licence check. |
| `platform.syslog.send.failures` | `false` | Also send each recorded platform failure (code and reference only). |

Up to four destinations. Every problem is listed at start-up with `SYSLOG_SETTINGS_INVALID`, naming each setting.

Example (TLS to the SIEM, with a client certificate):

```properties
platform.outbound.installation=ON_PREMISES
platform.outbound.allow-internal-addresses=true
platform.outbound.private-ca-file=/etc/app/corp-ca.pem
platform.syslog.enabled=true
platform.syslog.app-name=docapp
platform.syslog.destinations.siem.host=siem.corp.example
platform.syslog.destinations.siem.client-certificate.keystore=/etc/app/syslog-client.p12
platform.syslog.destinations.siem.client-certificate.password-secret=syslog/client-keystore
platform.syslog.send.check-changes=true
```

## 2. What a message looks like

```
<132>1 2026-12-20T21:14:03.120Z app-host-01 docapp 4242 SIGN_IN_REFUSED [meta sequenceId="1832"][platform@32473 entity="9f1c…" user="5b2e…" code="IDN_TEST_TOKEN_EXPIRED" method="OIDC" ref="R-0A1B2C3D4E5F"] A sign-in was refused
```

- `sequenceId` counts per destination from 1. A gap means messages were lost.
- `ref` is the request's reference (`X-Request-Id`), which also appears in the app's own log.
- Times are UTC with milliseconds.

## 3. When the collector is down or slow

- The app never waits for the collector. Events wait in the destination's buffer while the sender reconnects.
- When the buffer is full, the newest events are dropped. As soon as the collector takes messages again, the
  first message is `SYS_EVENTS_DROPPED` with `count`, `firstSequence` and `lastSequence` of the lost range, so you
  can see the gap in the SIEM itself.
- TLS and TCP give no acknowledgement: a message written just before a connection breaks can be lost without the
  sender knowing. The sequence numbers show it. UDP gives no delivery signal at all; use it only where loss is
  acceptable.
- The app's own audit record still has every event. Syslog is a copy for the SIEM.

## 4. Health and meters

- One health check per destination, `syslog:<name>`: having problems while reconnecting, with the buffer over
  80 % full, or after events were dropped in the last hour. Down when the address or the TLS handshake was refused
  (`SYS_ADDRESS_REFUSED`, `SYS_TLS_REFUSED`), since those do not fix themselves.
- Meters (when the app has Micrometer): `platform.syslog.events` (tags `destination`, `result` = `sent`,
  `dropped`, `refused`), `platform.syslog.buffered`, `platform.syslog.connected`.

## 5. Codes

| Code | What IT does |
|---|---|
| `SYS_COLLECTOR_UNREACHABLE` | Check the address, the port, that the collector runs, and the firewall. |
| `SYS_ADDRESS_REFUSED` | Use an allowed address; internal collectors need `platform.outbound.allow-internal-addresses=true`. |
| `SYS_PLAIN_NOT_ALLOWED` | Use TLS, or on premises set `allow-plain=true` for TCP or UDP. |
| `SYS_TLS_REFUSED` | Check the collector's certificate (trusted, names the host, not expired) and the client certificate. |
| `SYS_WRITE_FAILED` | The connection broke; the sender reconnects. Check the collector if it repeats. |
| `SYS_BUFFER_FILLING` | The collector is slow or down. |
| `SYS_EVENTS_DROPPED` | Find why the collector was down; raise `buffer.events` if outages are expected. |
| `SYS_EVENT_INVALID`, `SYS_EVENT_TOO_LONG`, `SYS_CATALOGUE_INVALID` | A fault in the app: report it to the app's supplier. |
| `SYSLOG_SETTINGS_INVALID` | Correct each setting the start-up message names. |
