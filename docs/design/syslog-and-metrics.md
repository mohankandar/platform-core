# Syslog / SIEM out and the metrics export (design note, release 1.5.0)

Status: approved 20 Dec 2026 (questions 1 to 5 answered as recommended). Built in steps: `platform-syslog` and its testkit first, then `platform-syslog-spring`, then the metrics rules.

Two things an installation's IT team asks for on day one:

1. **Security events into their SIEM** (Splunk, Elastic, QRadar, Sentinel, ArcSight, Graylog, rsyslog): the app
   hands events in, platform-core sends them as RFC 5424 syslog over TLS, TCP or UDP.
2. **Metrics into their monitoring** (Prometheus scrape, or OpenTelemetry push to a collector): the Micrometer
   meters platform-core already has, exported the way Spring Boot already does it, with platform-core's rules on
   top (no values, no names of people, bounded tag counts).

Neither ever carries document content, field values, secrets, tokens or names of people.

## 1. Modules

| Module | What | Depends on |
|---|---|---|
| `platform-syslog` (new) | plain Java, package `com.documentplatform.syslog`: event catalogue, RFC 5424 writer, senders (TLS, TCP, UDP), buffer, `SYS_*` codes, a `DependencyCheck` | `platform-errors`, `platform-outbound` (`AddressGuard`, `Installation`, `TrustBundle`, `ClientCertificate`); `platform-monitoring` optional (the check) |
| `platform-syslog-testkit` (new) | `MockCollector` (TLS, TCP, UDP on 127.0.0.1, framing checked, switches: down, slow reader, drop connection after N, refuse TLS, require client certificate), `RecordingSyslog` | test scope only |
| `platform-syslog-spring` (new, question 1) | `platform.syslog.*`, beans, start-up checks, the bridges of section 4.3, health and metrics | `platform-syslog`, Boot autoconfigure; monitoring-spring optional |
| `platform-monitoring-spring` (changed) | the metrics export rules of section 6 | Micrometer (optional, as today) |

`platform-syslog` and its Spring module go into the root module list and the BOM; the testkit into the BOM too
(test scope for apps), like every other testkit.

## 2. Events in: a catalogue, never free text

The app declares its event types once, the way it declares notification events and code enums today. Every
event is an instance of a declared type, and every value in it is checked against the declared kind. There is
no free-text field anywhere, so a document's text, a person's name or a field value has no place to go.

```java
SyslogEventType LOGIN_REFUSED = SyslogEventType.of("LOGIN_REFUSED", Severity.WARNING,
        "A sign-in was refused",                    // fixed text, ASCII, from the catalogue
        Param.id("entity"), Param.id("user"), Param.code("code"), Param.choice("method", "OIDC", "LOCAL"));

syslog.send(LOGIN_REFUSED.event()
        .with("entity", entitySlotId).with("user", userUuid).with("code", "IDN_TEST_TOKEN_EXPIRED")
        .with("method", "OIDC"));
```

| Param kind | Allowed value | Example |
|---|---|---|
| `id` | `[A-Za-z0-9._:-]{1,64}` (opaque IDs: UUIDs, slot IDs, `R-` references, record IDs) | `9f1c…`, `R-0A1B2C3D4E5F` |
| `code` | an upper-case code name `[A-Z][A-Z0-9_]{1,63}` | `INT_CANT_CONNECT` |
| `count` | a whole number, 0 to 2^63-1 | `3` |
| `choice` | one of the values listed in the declaration | `OIDC` |
| `time` | an `Instant`, written RFC 3339 UTC | `2026-12-20T21:14:03.120Z` |

- **User IDs, not names.** A person is an opaque ID (the identity UUID or the subject the login system gave);
  never an e-mail address, display name or user name. The `id` pattern refuses `@` and spaces, so an e-mail
  address cannot pass by accident; a value that looks like a token or key (`SafeText`) is refused too. A random
  secret shaped exactly like an opaque ID cannot be told apart from one: the app passes IDs. The SIEM maps the ID to a person with the app's own export if it must.
- **Message ID** = the event type's name, `[A-Z0-9_]{1,32}` (RFC 5424 limit). Severity is fixed per type.
- A value that fails its kind, an undeclared param or a missing required one is refused at `send` with
  `SYS_EVENT_INVALID` (param name only, never the value) and counted; nothing is sent for it. Declaring a type
  wrongly (bad name, a text that is not ASCII, two params with one name) fails at start-up with
  `SYS_CATALOGUE_INVALID`.
- Each event gets the request's `ReferenceId.current()` when there is one (`ref`), and a sequence number per
  destination (section 3) so the SIEM can see a gap.

## 3. On the wire: RFC 5424

```
<PRI>1 2026-12-20T21:14:03.120Z app-host-01 docapp 4242 LOGIN_REFUSED [meta sequenceId="1832"]
  [platform@32473 entity="9f1c…" user="5b2e…" code="IDN_TEST_TOKEN_EXPIRED" method="OIDC" ref="R-0A1B2C3D4E5F"]
  A sign-in was refused
```
(one line on the wire; wrapped here)

- **PRI** = facility × 8 + severity. Facility is a setting, default `local0` (16); severities are RFC 5424's
  eight.
- **HOSTNAME** = the setting `hostname`, else the machine's name; **APP-NAME** = `app-name` (required, ASCII,
  ≤ 48); **PROCID** = the JVM's process ID.
- **Structured data:** `meta sequenceId` (RFC 5424 §7.3.1, 1 to 2147483647 then wraps to 1, per destination),
  and one element with the event's params. Its SD-ID must be `name@<private enterprise number>`; we have no
  number of our own, so the default is `platform@32473` (32473 is the number reserved for examples, RFC 5612)
  and the setting `sd-id` lets an installation use its own (question 2). Param values escape `"`, `\` and `]`
  as RFC 5424 says (the kinds above never contain them; the escaping is there anyway).
- **MSG** = the type's fixed ASCII text, so no UTF-8 BOM is needed (several collectors show the BOM as junk).
- Size: a message is at most 2048 octets (RFC 5425 requires collectors to take that much); the catalogue's
  limits keep every event far below it, and a longer one is refused with `SYS_EVENT_TOO_LONG`, never cut.
- Format alternatives (CEF, LEEF, JSON over HTTP such as Splunk HEC) are out of 1.5.0; every SIEM listed above
  takes RFC 5424 over TLS (question 4).

## 4. Sending

### 4.1 Transports

| `transport` | Standard | Framing | Default port | Allowed |
|---|---|---|---|---|
| `TLS` (default) | RFC 5425 | octet counting | 6514 | always |
| `TCP` | RFC 6587 | octet counting, or `framing: LF` for old collectors | 601 | on premises with `allow-plain: true` only |
| `UDP` | RFC 5426 | one message per datagram | 514 | on premises with `allow-plain: true` only |

- **TLS:** TLS 1.2 or 1.3 only; the collector's certificate checked against the system's trusted CAs plus the
  installation's private CA (`TrustBundle`, `platform.outbound.private-ca-file`), and its name against the
  configured host (never "trust any"); optional client certificate for collectors that require one
  (`client-certificate`: PKCS#12 or keystore path, password by secret reference through `SecretResolver`,
  as integrations do).
- **Address:** every connect goes through `AddressGuard.checked(host)` as it is today: cloud metadata
  addresses always refused, internal addresses only when the installation allows them (on premises they
  usually do, since collectors are internal); the socket connects only to the address the guard returned
  (pinning), with the TLS name check and SNI on the configured name.
- **No proxy.** Syslog is not HTTP; a collector is reached directly, whatever `platform.outbound.proxy` says.
- Timeouts: connect 5 s, write 10 s (settings). A write that times out closes the connection.
- Reconnect waits: `reconnect-min` (1 s) doubling to `reconnect-max` (60 s), with jitter.
- Up to 4 destinations (for example the SIEM and a local rsyslog); each has its own buffer, connection and
  sequence numbers, so a slow one never holds up the other.

### 4.2 Buffer and back-pressure

`Syslog.send(event)` checks the event, puts it in the destination buffers and returns at once. It **never
blocks the app's thread and never throws** because a collector is down; a collector problem never fails a
request.

- **Bounded buffer** per destination: 10 000 events (setting `buffer.events`, 100 to 1 000 000). One sender
  thread per destination writes from it.
- **Collector down:** the sender reconnects with back-off (1 s doubling to 60 s, with jitter) and keeps the
  buffer. Events wait; nothing is dropped while there is room.
- **Buffer full:** the newest events are dropped and counted (never the oldest, so the order the SIEM sees has
  one hole, not many). When the sender is writing again, the first message is a platform event
  `SYS_EVENTS_DROPPED` (severity WARNING) with `count`, `firstSequence` and `lastSequence` of the lost range,
  so the gap is visible in the SIEM itself, not only in our metrics.
- **What TCP and TLS cannot promise:** RFC 5425 has no acknowledgement. Messages written just before a
  connection breaks can be lost without the sender knowing; the sequence numbers let the SIEM see that gap.
  UDP gives no delivery signal at all. Both are said plainly in the install guide. The app's own audit record
  stays the record; syslog is a copy for the SIEM (question 3 offers a catch-up feed for installations that
  need every event).
- **At least once:** a write that times out just as it finished closes the connection, and the message is written
  again after the reconnect, with the same `sequenceId`; the collector can recognise the repeat.
- **Shut-down:** on stop the sender drains for up to 5 s (setting), then counts what is left as dropped and logs
  one line `code=SYS_EVENTS_DROPPED count=…`.

### 4.3 What platform-core sends on its own (Spring module; each one a setting, off by default)

- `send.check-changes`: a monitoring check changed state (`MonitoringEvent`: check name, group, state, code).
- `send.failures`: a `FailureLog` line (code and reference only; never the cause text, which can name an
  address). The failure log has no listener, so it is read every 5 s; a burst of more than its 200 between two
  reads is sent as the newest 200.
- Licence state changes need no setting of their own: the licence check's state changes come through
  `send.check-changes`.

The app's own events (sign-ins, grants, exports, erasures, settings changes) are the app's to declare and send;
platform-core does not guess which of the app's records are security events.

## 5. Health, metrics and logs of the sender

- The app's event types come from its `SyslogCatalogue` beans (several are joined; two types with one name stop
  the app), plus platform-core's own (`PlatformEvents`).
- `DependencyCheck` `syslog:<destination>` (when platform-monitoring is there): WORKING while writing;
  HAVING_PROBLEMS when reconnecting, the buffer is over 80 % or events were dropped in the last hour
  (`SYS_COLLECTOR_UNREACHABLE`, `SYS_BUFFER_FILLING`, `SYS_EVENTS_DROPPED`); DOWN when the collector refused TLS
  or the client certificate (`SYS_TLS_REFUSED`), since that does not fix itself. Never `required`, so never
  readiness, unless the setting `required: true` (an installation whose rules say "no SIEM, no service").
- Meters: `platform.syslog.events` (counter; tags `destination`, `result` = `sent` / `dropped` / `refused`),
  `platform.syslog.buffered` (gauge; `destination`), `platform.syslog.connected` (gauge 0/1; `destination`).
- Logs: one key=value line per state change of a connection (`destination=… state=… code=…`); never an
  event's params.
- No database: like monitoring, the syslog module stores nothing (no new rights for the app's user).

## 6. The metrics export

### 6.1 What Spring Boot already does (and we do not repeat)

- **Prometheus scrape:** the app adds `io.micrometer:micrometer-registry-prometheus` (version managed by Boot
  4.2: 1.18.0) and exposes the `prometheus` actuator endpoint. Boot formats every meter; platform meters show as
  `platform_monitoring_check_state`, `platform_integration_attempts_total`, and so on.
- **OpenTelemetry push (OTLP over HTTP):** the app adds `io.micrometer:micrometer-registry-otlp` (1.18.0) and sets
  `management.otlp.metrics.export.url` (and headers, step, resource attributes) in Boot's own settings.

platform-core adds no exporter of its own and no second set of settings for what Boot already has.

### 6.2 What platform-monitoring-spring adds

1. **Tag rules on every meter (a `MeterFilter` bean, `PlatformMeterRules`):**
   - Tag keys that name people are dropped from every meter, ours and the app's: `user`, `user.id`, `username`,
     `user.email`, `email`, `email.address`, `mail`, `principal`, `full.name`, `name.full`, plus the setting
     `metrics.denied-tags`, compared in lower case without `. _ -` (so `user_id` and `userId` too); the drop is logged
     once per meter name, `MON_METRIC_TAG_DENIED`, naming the meter and the key, never the value. A series refused
     at one tag takes no room in another tag's values; a common tag may not use a denied name.
   - Tag values on `platform.*` meters must look like names (`[A-Za-z0-9._:-]{1,64}`); any other value is
     replaced by `invalid` and logged once (`MON_METRIC_TAG_INVALID`).
   - At most 500 distinct values per tag key on a `platform.*` meter (setting); beyond that new series are not
     made and the limit is logged once (`MON_METRIC_TAGS_LIMITED`). A wrong tag can never blow up the
     installation's Prometheus.
2. **Common tags** (setting `metrics.common-tags`, for example `installation: plant-7`), checked by the same
   value rule; Boot's own `management.metrics.tags.*` keeps working.
3. **The syslog meters** of section 5 live in `platform-syslog-spring` (`SyslogMeters`, a `MeterBinder`), next to
   what they measure.
4. **OTLP through platform-outbound** (setting `metrics.otlp.via-outbound`, off by default, like the mail and
   webhook settings of 1.3.0): an `OtlpMetricsSender` bean over `Outbound`, which Boot's OTLP registry uses in
   place of its own, so the push gets the
   address guard, the proxy and the private CA. Without it, the OTLP registry's own JDK client is used (no
   proxy, no guard). Question 5.
5. **A start-up warning** (`MON_METRICS_ON_APP_PORT`, INFO) when the `prometheus` endpoint is exposed on the
   app's own port rather than a separate management port; the install guide says to put it on the management
   port, reachable only from the monitoring network. Metrics hold no values, but they show how busy each
   integration is.

### 6.3 No values, no names: the meters as they are

The existing meters already follow the rule (`check`, `group`, `integration` = the integration's numeric ID,
`outcome`). The install guide lists every platform meter with its type and tags; `StableNamesTest` gets the
meter names (append only), so a dashboard built on 1.5.0 keeps working.

## 7. Settings (`platform.syslog.*`, Spring module)

| Setting | Default | Rule |
|---|---|---|
| `enabled` | `false` | |
| `app-name` | none | required when enabled; ASCII, ≤ 48 |
| `hostname` | machine name | ASCII, ≤ 255 |
| `facility` | `local0` | RFC 5424 facility name |
| `sd-id` | `platform@32473` | `name@digits` |
| `destinations.<name>.host`, `.port` | none, by transport | required |
| `destinations.<name>.transport` | `TLS` | `TLS`, `TCP`, `UDP`; plain only on premises with `allow-plain` |
| `destinations.<name>.allow-plain` | `false` | refused on the hosted service |
| `destinations.<name>.framing` | `OCTET_COUNTING` | `LF` for TCP only |
| `destinations.<name>.client-certificate.*` | none | as integrations' keystore settings; password by secret reference |
| `destinations.<name>.buffer.events` | 10 000 | 100 to 1 000 000 |
| `destinations.<name>.connect-timeout`, `.write-timeout`, `.drain-on-stop` | 5 s, 10 s, 5 s | |
| `destinations.<name>.reconnect-min`, `.reconnect-max` | 1 s, 60 s | min ≤ max |
| `destinations.<name>.required` | `false` | |
| `send.check-changes`, `send.failures` | `false` | |

Every problem is listed at start-up with `SYSLOG_SETTINGS_INVALID`, as the other modules do.

## 8. Codes (`SyslogCode`, `SYS_*`, texts in `SyslogCode.codes.properties`)

| Code | Kind | When |
|---|---|---|
| `SYS_EVENT_INVALID` | REFUSED | a value fails its kind, an undeclared or missing param |
| `SYS_EVENT_TOO_LONG` | REFUSED | the message would pass 2048 octets |
| `SYS_CATALOGUE_INVALID` | REFUSED | an event type declared wrongly (start-up) |
| `SYS_COLLECTOR_UNREACHABLE` | FAILED | connect failed or timed out; retrying |
| `SYS_ADDRESS_REFUSED` | REFUSED | the address guard refused the collector's address |
| `SYS_PLAIN_NOT_ALLOWED` | REFUSED | TCP or UDP without `allow-plain`, or on the hosted service |
| `SYS_TLS_REFUSED` | FAILED | the TLS handshake failed: certificate, name or client certificate |
| `SYS_WRITE_FAILED` | FAILED | the connection broke while writing; reconnecting |
| `SYS_BUFFER_FILLING` | INFO | the buffer passed 80 % |
| `SYS_EVENTS_DROPPED` | FAILED | the buffer was full or the app stopped; count and sequence range given |
| `SYS_STOPPED` | REFUSED | an event sent after syslog out was stopped |
| `SYSLOG_SETTINGS_INVALID` | REFUSED | the settings, every problem listed |
| `MON_METRIC_TAG_DENIED`, `MON_METRIC_TAG_INVALID`, `MON_METRIC_TAGS_LIMITED`, `MON_METRICS_ON_APP_PORT` | INFO | section 6.2 (`MetricsCode` in monitoring-spring) |
| `MON_METRICS_PUSH_FAILED` | FAILED | the OTLP push through platform-outbound failed (the outbound code or the status only) |

## 9. Libraries

| Library | Version | Licence | Where |
|---|---|---|---|
| none for syslog | — | — | RFC 5424/5425/5426/6587 written on the JDK's sockets and `SSLSocket` (a few hundred lines; the libraries that exist are old, logging-framework appenders, or GPL) |
| `io.micrometer:micrometer-registry-prometheus` | 1.18.0 (Boot 4.2) | Apache-2.0 | optional / test in monitoring-spring; brings `io.prometheus:prometheus-metrics-*` 1.10.0, Apache-2.0 |
| `io.micrometer:micrometer-registry-otlp` | 1.18.0 (Boot 4.2) | Apache-2.0 | optional in monitoring-spring (the `OtlpMetricsSender` over platform-outbound); its OpenTelemetry protocol classes are shaded inside the jar, so it brings no other library (only `micrometer-core` and `jspecify` 1.0.1, Apache-2.0) |

Both registries are the app's choice; platform-core never puts them on an app's runtime classpath.

## 10. Tests (first, against local test collectors only)

- Writer: exact RFC 5424 bytes for each kind, escaping, PRI, sequence wrap, 2048 limit; every refusal of
  section 2 with the param name and never the value in the code's details.
- TLS tests that need a handshake to succeed are skipped where something on the machine re-signs TLS to
  127.0.0.1 (the owner's laptop); they run on CI.
- Senders against `MockCollector`: TLS (private CA, wrong name refused, client certificate required and given),
  TCP octet counting and LF, UDP; address guard refusals (metadata address, internal when not allowed, plain on
  the hosted service); pinning (the guard's address is the one connected to).
- Back-pressure: collector down then up (nothing lost while there is room, order kept), buffer full (newest
  dropped, `SYS_EVENTS_DROPPED` first with the right range), slow collector (app's `send` never waits: timed),
  two destinations (one down does not slow the other), drain on stop.
- Spring: settings (every problem listed), the bridges, the check and meters; the metrics rules on a registry
  (denied keys, invalid values, the cardinality cap, common tags), Boot's Prometheus registry with these rules applied, scraped,
  a mock OTLP receiver (JDK `HttpServer` in the monitoring testkit) for the push with and without
  `via-outbound`.
- The no-value guard: a test that sends every declared kind with a planted e-mail address, a sentence and a
  secret-looking string and checks the collector got none of them.

## 11. Questions (design chat), each with my recommendation

1. **A `platform-syslog-spring` module** (my assignment names `platform-syslog` + testkit only). Recommend yes:
   every capability has its plain module and its `-spring` wiring, and the settings, bridges and health need
   Spring.
2. **SD-ID default `platform@32473`** (the documentation number) until the owner registers an IANA private
   enterprise number (free, takes a few weeks). Recommend: ship with the setting and this default, and the
   owner applies for a number; the default changes in a later release with a note.
3. **Catch-up for installations that must not lose an event:** a port `SyslogFeed` the app implements over its
   own audit table (`after(position, limit)`), the sender keeping its position in a small file next to the
   erase log. Recommend **not in 1.5.0**: the bounded buffer plus visible gaps is what most SIEM feeds do; add the
   feed when a customer asks.
4. **Formats:** RFC 5424 only in 1.5.0; CEF and Splunk HEC later on request. Recommend yes.
5. **OTLP through platform-outbound** off by default (as `via-outbound` for mail and webhooks), or on by
   default when platform-outbound is present. Recommend off by default for 1.5.0, the same as 1.3.0's settings,
   with the install guide saying to turn it on behind a proxy.
6. **Who reviews:** D (as START-HERE says). No question, noted.
