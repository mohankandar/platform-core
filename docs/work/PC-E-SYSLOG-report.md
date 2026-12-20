# PC-E-SYSLOG report · syslog / SIEM out

Built from the approved design note `docs/design/syslog-and-metrics.md`, in two pull requests into `next`:

- #114 `platform-syslog` and `platform-syslog-testkit`, head `701571a`, merge commit `cc16d92`;
- #117 `platform-syslog-spring`, head `82e22c7`, merge commit `6488aab`.

Session D looked at both. Both passed after the fixes below, and `verify` was green on both.

## Done

- **`platform-syslog`** (plain Java; platform-errors and platform-outbound, platform-monitoring optional):
  - the app declares its event types (`SyslogEventType`): message ID, severity, fixed ASCII text, params of kind ID,
    CODE, COUNT, CHOICE or TIME. There is no free-text kind. A problem names the param, never its value;
  - RFC 5424 messages: `[meta sequenceId]` per destination, SD-ID setting (default `platform@32473`), at most 2048
    octets, refused and never cut;
  - TLS (RFC 5425, TLS 1.2 / 1.3, name check, private CA, optional client certificate), TCP (RFC 6587, octet
    counting or LF) and UDP (RFC 5426). TCP and UDP only on premises with `allowPlain`. Every connect goes through
    `AddressGuard` with pinning, with no proxy;
  - `send` never blocks or throws because of a collector. Each destination has a bounded buffer and reconnect
    back-off. When the buffer is full the newest event is dropped, and `SYS_EVENTS_DROPPED` with the lost sequence
    range is sent first once sending works again. On stop the buffer drains for a set time;
  - `monitoring.SyslogChecks`: one check `syslog:<name>` per destination. DOWN on a refused address or TLS. Never
    required unless the destination says so;
  - `SYS_*` codes with their texts.
- **`platform-syslog-testkit`**: `MockCollector` (TLS, TCP, UDP on 127.0.0.1, framing checked, stop and restart,
  pause reading, close connections, a client certificate required). It holds the module's tests.
- **`platform-syslog-spring`**:
  - `platform.syslog.*` settings with every problem listed by name (`SYSLOG_SETTINGS_INVALID`, failure analyzer),
    under the `Installation` of platform-outbound-spring;
  - the `Syslog` bean on the app's `SyslogCatalogue` beans and `PlatformEvents`;
  - one `DependencyCheck` per destination;
  - the bridges `send.check-changes` and `send.failures`, both off by default: code and reference only, never cause
    text;
  - meters `platform.syslog.events`, `.buffered`, `.connected`;
  - install guide `docs/install/syslog.md`.

## Fixes from D's looks

- #114:
  - SNI is decided by the form of the address, not by its last character: a host name ending in a digit (such as `siem01`) now gets SNI, and only an IP address goes without;
  - a message's length is checked once in `send`, against the longest sequence number, before any destination takes it, so either every destination takes it or none does;
  - `DROPPED` is reserved: a catalogue naming it gives `SYS_CATALOGUE_INVALID`;
  - the idle sender waits on a monitor instead of spinning;
  - the design note says delivery is at least once.
- #117:
  - the start-up line names only the destination and its transport;
  - an invalid check-change event is logged once as a warning.

## Proofs

- `platform-syslog-testkit`: 46 tests green, 3 of them added for D's look. The 2 TLS-success tests skip on the
  owner's laptop, where Norton re-signs loopback TLS, and pass on CI.
- `SyslogWiringTest`: 10 green. The app check (`AppContextTest`, `FailureReportsTest`) starts the module alone and
  with all the others.
- The catalogue, public-API record, stable API and names, and the product-name guard are green.
