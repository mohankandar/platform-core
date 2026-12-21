# platform-core 1.5.0

**Not released yet.** Notes collected while the round is open.

**Requires Spring Boot 4.2 and Java 21.** A minor release on 1.4.0.

**No other product's name or behaviour in code.**

## Also changed

- `platform-integration-spring`: with `platform-jobs-spring` in the app, the background work runs as the jobs
  `integration.callbacks`, `integration.credentials` and `integration.purge` in place of the integration worker's own
  thread. **Callbacks now pause after a database restore** (until the erase replay) **and once the licence's grace period
  has ended**, and go out when the gate opens. The two one-instance jobs need the jobs table. Without platform-jobs-spring,
  or with `platform.jobs.enabled=false`, nothing changes. `docs/install/integration.md` section 1.
- `platform-notifications-spring`: with `platform-jobs-spring` in the app, the regular check (alerts for ongoing
  problems, due summaries, the approval links' expiry notices and clean-up) runs as the job `notifications.tick` on
  every instance, every `tick-interval` as before. **Notifications now pause after a database restore** (until the
  erase replay): neither the check nor the sender runs while the work gate's `erase-log` condition is closed, and the
  waiting messages go out when it opens. The licence does not hold them back. Without platform-jobs-spring, or with
  `platform.jobs.enabled=false`, nothing changes. `docs/install/notifications.md` section 6.
- `platform-monitoring-spring`: the diagnostic bundle's `schemas.txt` also lists the jobs table's version
  (`job_schema_version`), when the app has it.
- `platform-notifications`, `-spring`: a delivery code that is not tried again no longer says "It is tried again"; its
  message says it waits for IT. `mail.security=NONE` with a login logs a warning at start-up naming the setting (the
  login travels unencrypted); nothing else changes. `docs/install/notifications.md` section 1.
- `platform-identity-core`, `-spring`: test sign-ins for SAML and LDAP login systems, `SamlTestSignIn` (metadata from its
  address or a file: entity ID, its `validUntil`, signing certificates in their dates, the signature against a pinned certificate, an https
  single sign-on address, the groups attribute) and `LdapTestSignIn` (ldaps or StartTLS on the configured name, bind,
  exactly one user, the groups counted), with `IDN_TEST_SAML_*` and `IDN_TEST_LDAP_*` codes. LDAP connects through the new
  port `DirectorySockets`; identity-spring builds it, and both test sign-ins, on `platform.outbound.*`. Not yet part of the
  login-connection drafts. `docs/install/identity.md` section 6.
- `platform-identity-core`: the success codes of `ActivationOutcome.Result` and `TimeZoneOutcome.Result` have their own
  message (for example "The entity is activated.") instead of the refusal text "could not be changed / set".
  `ALREADY_SUSPENDED` and `NOT_SUSPENDED` (nothing changed, `refused()` false) are now kind INFO, not REFUSED. No code
  name changes.
- `platform-licensing`: `LicensingSchema.verify` runs on `SchemaCheck`. Codes, exception and the order of the refusals
  are unchanged. Two texts change, so read the codes, not the words, if a script matches them: when no table is there,
  the message lists the missing tables instead of "none of the lic_ tables exist"; at the right version it reads
  "missing at version N: t1, t2" instead of "incomplete at version N, missing: …". `LIC_CHECK_FAILED` carries the SQL
  state only, no driver exception as its cause (the driver's text can name the database's host and login).
- Build only: UnboundID LDAP SDK 7.0.7 (Apache 2.0) in identity-core's tests only.
