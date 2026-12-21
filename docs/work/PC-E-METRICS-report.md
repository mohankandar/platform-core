# PC-E-METRICS report · metrics export rules

Built from the approved design note `docs/design/syslog-and-metrics.md` section 6, in pull request #120 into
`next`: head `abbc484`, merge commit `b87c9b8`. Only the metrics part of `platform-monitoring-spring` is touched.
Session D looked at it. It passed after the fixes below, and `verify` was green.

## Done

Spring Boot does the exporting (Prometheus scrape, OTLP push). `MetricsExportAutoConfiguration` adds, under
`platform.monitoring.metrics.*`:

- `PlatformMeterRules`, a filter on every meter, the app's own included:
  - tags naming people are removed. Names are compared in lower case without `.`, `_` and `-`. The fixed list is
    user, userid, username, useremail, email, emailaddress, mail, principal, fullname and namefull, plus
    `denied-tags`;
  - a `platform.*` tag value that is not a plain name is exported as `invalid`;
  - a `platform.*` tag takes at most `max-tag-values` (default 500) distinct values. After that no new series is
    made. Every tag is checked before any value is counted, so a series refused at one tag takes no room in
    another;
  - each case is logged once, with its code, the meter and the tag name, never the value.
- `common-tags.<name>` on every meter. A common tag named for a person is a start-up problem.
- `otlp.via-outbound` (off by default): the OTLP push goes through `Outbound`, with the proxy, the private CA and
  the address rules. A failure carries `MON_METRICS_PUSH_FAILED`.
- `MON_METRICS_ON_APP_PORT` in the log when the prometheus endpoint is on the app's own port. The exposure list is
  read in both its comma and YAML forms.
- Codes `MetricsCode` (`MON_METRIC_*`, `MON_METRICS_*`).
- The meter names and the settings prefix are held stable by `StableNamesTest`.
- `docs/install/monitoring.md` section 7.

Libraries: `micrometer-registry-otlp` 1.18.0 (Apache-2.0), optional. Its protocol classes are shaded, so it brings
no other library. The Prometheus registry is test only.

## Fixes from D's look

- People's tags are matched in the normalised form, and the fixed list is longer.
- The value limit checks every tag first and holds one lock per meter. This runs only when a meter is registered,
  never on the hot path.
- A denied common-tag name is refused at start-up.
- The exposure list is bound through Spring's Binder.

## Proofs

- `MetricsExportTest`: 11 green. The 3 tests for D's look fail on the code before the fixes.
- All `platform-monitoring-spring` tests are green.
- The app check, with both registries as a real app would have, is green. So are the catalogue and the
  product-name guard.
