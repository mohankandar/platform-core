# platform-core 1.4.0

> **WITHDRAWN: do not use. No product may adopt this release.**
>
> **SECURITY WARNING (D-046): tenant-isolation defect.**
>
> **Affected versions:** every platform-core release from **0.1.0 through 1.4.0**, release candidates included (another customer's entities: 0.1.0 to 1.4.0; another customer's platform-wide roles: 0.3.0 to 1.4.0).
>
> **The defect:** when two customers in one database have ACTIVE login connections with the same key (product, provider, issuer and API audience), people of one customer can reach the other customer's entities through a group of the same name, and from 0.3.0 also get the other customer's platform-wide (staff) roles.
>
> **Until a fixed release:** keep one customer per database, or run this check on each product database; it returns no rows when no login key is shared:
>
> ```sql
> select product_code, provider_id, issuer_uri, api_audience, count(distinct tenant_id) as customers
> from idn_login_connection where status = 'ACTIVE'
> group by product_code, provider_id, issuer_uri, api_audience having count(distinct tenant_id) > 1;
> ```
>
> A fixed release will be announced here. The tag and the published packages are kept unchanged as a record; they are not removed or replaced.

**Requires Spring Boot 4.2 and Java 21.** A minor release on 1.3.0. Every module has the same version. Import `platform-bom`
1.4.0. Published to GitHub Packages, `https://maven.pkg.github.com/mohankandar/platform-core`.

**No other product's name or behaviour in code.**

## Modules

New in this release (all in the BOM): `platform-database`, `platform-database-spring`, `platform-web`, `platform-web-spring`,
`platform-syslog`, `platform-syslog-spring`, `platform-syslog-testkit`, `platform-images`, `platform-images-testkit`,
`platform-integration-sftp`, `platform-integration-sftp-testkit`, `platform-jobs`, `platform-jobs-spring`,
`platform-jobs-testkit`. Every 1.3.0 module stays, with the changes below.

## Behaviour change

Four security fixes change what an app does after the upgrade, as exceptions to "new settings keep today's behaviour".

| Module | Before | Now | To get the old behaviour |
|---|---|---|---|
| `platform-notifications-spring` | An app with approval types and no `ApproverCheck` bean used the recipient list as the approver list, so a person whose approver role was taken away could still decide | It does not start: `NOTIF_APPROVER_CHECK_MISSING`. Define an `ApproverCheck` | `platform.notifications.approvals.recipients-are-approvers=true` (a warning at each start) |
| `platform-monitoring-spring` | The support bundle held the settings of every imported config file whose name did not look secret | Only the app's own `application*` files in the default places, the command line and `spring.application.json`. The names of the rest are listed in `configuration-left-out.txt` | Name each file: `platform.monitoring.support-bundle.include-imports=extra.yml` |
| `platform-setup`, `platform-licensing` (licence command) | The setup command and the licence command connected to a database on another machine without TLS, or with TLS that does not check the server | They refuse it before connecting: `SETUP_DB_ADDRESS_REFUSED` / exit code 2, with `DATABASE_TLS_REQUIRED`. A database on another machine needs `sslmode=verify-full` and `sslrootcert` in the address. A host, service or `sslfactory` parameter in the address is refused too (`docs/install/database.md`) | None: the database rule has no switch |
| `platform-identity-jdbc`, `platform-identity-testkit` | When the ACTIVE login connections of two customers had the same provider ID, issuer and audience, a signed-in person was offered the entities of both customers for a group name both had granted, and one customer's platform grants applied to people of the other | Sign-in through such a key is refused (`POLICY_UNAVAILABLE`, platform roles `NO_ADMISSION_POLICY`) until each customer has its own connection; one customer per key works as before. Activating or rolling back to such a key is refused: `IDN_CONNECTION_KEY_IN_USE` (`LoginConnections`), `SETUP_OTHER_CUSTOMER_INSTALLED` (setup rollback). An app's own `LoginConnectionStore` implements `keyActiveForAnotherCustomer`, or activation is refused | None |

An app whose settings file sits in an extra location (`spring.config.additional-location`, `spring.config.location`) must name that
file in `include-imports`, or support no longer sees its settings.

## New: a wrapping key per entity (`platform-crypto`, `-testkit`)

Off unless the app uses it. A `KeyScope` names a customer's own key or one entity's key; `ValueCipher`, `RecordCipher`,
`StreamCipher` and `KeyService` take it beside every 1.x call, which keeps using the customer's key. Data under an
entity's key names the entity in front of its wrapped key (`en1.<entity>.`), so another entity's data is refused before
any key is used (`CRYPTO_WRONG_ENTITY`). `rewrap` with an entity as the target moves data from the customer's key. Design:
`docs/design/entity-keys.md`.

**No return to 1.3.0 after switching on:** 1.3.0 cannot read data under an entity's key.

**Vault policies, before upgrading:**

- `platform-crypto-offboard` gets `list` on `transit/keys`. Without it, customer exit (`crypto destroy-customer-keys`)
  refuses with `CRYPTO_PERMISSION_DENIED` and destroys nothing, because it can no longer prove that no entity key is left.
- `platform-crypto-app` gets `update` on `transit/encrypt/customer-*`, for the move. It never creates a key.

Known limit: uploaded client certificates stay under the customer's key in 1.4.0.

**Switching it on** (`platform-crypto-spring`, `platform-setup`, `platform-fields`, `platform-identity-core`):

- `setup apply` makes a wrapping key for every licensed entity (existing keys left alone), listed under "Entity keys:".
- `platform.crypto.entity-keys.enabled` (default `false`) gives a `KeyScopes` bean; `FieldValues.withKeyScopes` seals
  new case field values under the entity's key. Without it, nothing changes.
- When it is on, the app does not start while an ACTIVE entity has no key (`CRYPTO_ENTITY_KEY_MISSING_AT_START`; only
  when identity's tables are the app's), and `SlotActivation` with the new `EntityReadiness` hook refuses activate and
  resume with `ENTITY_NOT_READY` and its reason. `ActivationOutcome` gains a `reason`; its 3-argument constructor stays, but a record pattern on it needs one more component.
- Install guide: `docs/install/crypto.md` section 4a.

**Old key versions** (`platform-crypto`, `-spring`, `platform-fields`, `platform-integration`):

- `KeyVersionsInUse`: each store says the oldest key version it still uses per key. Built in: case fields
  (`FieldValues.keyVersionsInUse()`) and uploaded certificates (`CredentialKeyVersions`); the app adds its own and
  names them all as beans.
- `KeyVersionRaise`: switching old versions off (`min_decryption_version`), wrapped by the app as its own command.
  Refused while older data or data of unknown version remains, and inside the backup retention after the last full
  rewrap. New Vault policy `platform-crypto-raise` for that run only (`min_decryption_version` and nothing else,
  proven on Vault).
- The daily check `key-versions` (with platform-monitoring): DOWN when stored data no longer opens.
- **Fields schema V4** (`V4__fields_wrap_key.sql`): two nullable columns on `fld_record` and an index, no new
  rights. Run it in the fields schema run after V3; stop 1.3.x instances first (they refuse version 4). Records
  written before count as "version not known" until the app's rewrap records them.
- New codes: `CRYPTO_KEY_VERSION_CUT_OFF`, `CRYPTO_KEY_VERSIONS_UNKNOWN`, `CRYPTO_KEY_VERSION_IN_USE`,
  `CRYPTO_RAISE_INSIDE_BACKUP_RETENTION`, `CRYPTO_RAISE_REQUEST_INVALID`. `ValueStore` gains `wrapCounts` (a default
  that an app's own store may implement); `StoredRecord` gains `wrapEntity` and `wrapVersion` (its 9-argument
  constructor stays).

## New

- `platform-database` and `platform-database-spring`: every Hikari pool of the app has its address checked (a database on another
  machine only over `sslmode=verify-full`) and carries time limits, `platform.database.statement-timeout` (120s),
  `idle-in-transaction-timeout` (600s) and `socket-timeout` (150s): shorter allowed, longer refused. An app that adds
  `platform-database-spring` needs no code; a pool setting that would replace the limits stops the start
  (`DATABASE_*` codes, `docs/install/database.md`). Uses HikariCP 7.1.0 (Apache 2.0), the version Spring Boot 4.2 manages,
  as an optional dependency.
- `platform-database`: `SchemaCheck` (package `com.documentplatform.database.schema`), the start-up check of a module's
  tables in one place: version table, expected version, tables, functions and their rights, optional indexes, and
  whether the app's user owns a table or may create in the schema. Each module passes its own codes, so no code name
  changes; the modules move onto it one at a time. A module that moves keeps its codes, but two of its messages take
  SchemaCheck's wording, which names the missing tables, and a failed check no longer carries the driver's exception
  (whose text can name the database's host and login), only its SQL state.
- `platform-web` and `platform-web-spring` (in the BOM): the request size limit for every request body that is not a
  file (`platform.web.max-request-body`, default 2 MB; the file types it leaves alone are `platform.web.exempt-types`,
  default `multipart/*,application/pdf`, which have the larger `platform.web.max-file-body`, default 100 MB), refused with HTTP 413 and `WEB_REQUEST_TOO_LARGE` through the app's own error
  handling; wrong settings stop the start (`WEB_SETTINGS_INVALID`). `CsvCells` for CSV exports. Guide:
  `docs/install/web.md`.
- `CsvCells` also catches a cell that starts with a tab or a carriage return (after any leading spaces), which some
  spreadsheets drop before reading what follows as a formula. Such a cell now gets a leading `'` as well. An app
  that moves from its own copy, which caught only `= + - @`, sees that change in its exports.
- `platform-syslog`, `platform-syslog-spring` (`-testkit` for tests): the app's security events out to the
  installation's SIEM as RFC 5424 syslog, from event types the app declares (fixed text, typed parameters, never free
  text), over TLS (plain only when allowed), with a buffer, reconnects and a monitoring check. Guide:
  `docs/install/syslog.md`; design: `docs/design/syslog-and-metrics.md`.
- `platform-monitoring-spring`: metrics export rules (`platform.monitoring.metrics.*`): tags naming people removed from
  every meter, a cap on tag values, common tags, and the OTLP push optionally through `platform.outbound.*`
  (`micrometer-registry-otlp` 1.18.0, Apache-2.0, optional). Design: `docs/design/syslog-and-metrics.md`.
- `platform-images` (`-testkit` for tests): images to PDF (TIFF, JPEG, PNG) with limits on pages, pixels and sizes,
  on Apache PDFBox 3.0.8 and the JDK's own image readers. Design: `docs/design/images.md`.
- `platform-integration-sftp` (`-testkit` for tests): a folder export's folder or a watched folder's root on an SFTP
  server, password or key by secret reference, the server's host key always pinned (Apache MINA SSHD 2.21.0, Apache-2.0;
  Bouncy Castle 1.87, MIT). Design: `docs/design/sftp.md`.
- `platform-jobs`, `platform-jobs-spring` (`-testkit` for tests): shared job helpers: jobs that run on one instance
  (a lease in the database) or on every instance, a work gate (erase guard, licence, the app's conditions), monitoring.
  Schema `db/platform/jobs` version 1. Guide: `docs/install/jobs.md`; design: `docs/design/jobs.md`.

## Also changed

- `platform-integration`: `IntegrationSchema.verify` runs on `SchemaCheck`; codes and exception unchanged, two
  messages name the missing tables, and `INT_CHECK_FAILED` carries the SQL state only, no driver exception.

- `platform-crypto`: `Unwrapped.isItemError` is also true for `CRYPTO_WRONG_ENTITY`. A call that passes a bare `null` as
  the customer to a method that now also takes a `KeyScope` no longer compiles (two overloads); cast it to `CustomerId`.

- `platform-errors`: `SafeText` removes the role ID and secret ID of a Vault login, by name and, under a Vault name, by their
  UUID form.
- `platform-monitoring`: `DiagnosticBundle.Inputs` has a last component `leftOutSources`; its 5-argument constructor stays. (An app that
  deconstructs `Inputs` with a record pattern adds one component.)
- `platform-errors`: `HasPlatformCode.codeOf(Throwable)`, the first code in a failure's cause chain (never its message; at
  most 16 levels; a chain that loops ends).
- `platform-outbound`: `RetryAfter.waitFor(header, now, longest)`, the wait to keep, capped; empty for none, zero or a
  past date. `parse` is unchanged.
- `platform-outbound`: `AddressGuard` refuses more for every caller: `metadata.azure.com` always, and `192.0.0.0/24` and
  `240.0.0.0/4` unless internal addresses are allowed (an app kept these refusals for itself). New
  `AddressGuard.forInstallation(installation, internalHosts)`: internal addresses for named hosts only, never on the
  hosted service and never the machine itself (`localhost` may not be named; a named host that resolves to loopback is
  refused); every existing constructor and call is unchanged.
- `platform-errors`: `SafeText.url(value)`, a configured URL as it may be logged: scheme, host, port and path; the user
  part, query and fragment go, and so does a path segment of 16+ characters mixing letters and digits (a webhook's key).
- `platform-outbound`: `ProxyTunnel.open(installation, [guard,] secrets, host, port, connectTimeout)`, a plain socket for
  protocols other than HTTP (SMTP, SFTP): the address check first, then the installation's proxy (`CONNECT host:port`
  with its Basic sign-in) or, without a proxy or for a bypassed host, directly to the checked addresses. `OUT_*` codes.
- `platform-notifications`, `-spring`: the mail server's connection follows `platform.outbound.*` when `via-outbound` is set
  (off by default): through the proxy's tunnel or straight to the checked address, STARTTLS and TLS on the configured name,
  the private CA trusted. New port `transport.SocketTransport`, new `EmailChannel` constructor, setting
  `mail.allow-port-25` (and per server; on premises only). The 1.3.0 warning "its SMTP connection follows in 1.5.0" is gone.
  `MAIL_OUTBOUND_REFUSED` is kind REFUSED now, and its message no longer says it is tried again.
- `platform-monitoring`, `-spring`: the mail check `channel-mail` (and `channel-mail-<name>`) of a server whose setting says
  `via-outbound` connects the way the sender does, through `platform.outbound.*`; a refusal by those rules is the new
  `MON_CHANNEL_OUTBOUND_REFUSED` with the outbound code (before, the check connected directly and could show DOWN behind a
  proxy). New `ChannelCheck.mail(name, settings, host, port, Connector)` and `ChannelCheck.Refused`.
- Build only: GreenMail 2.1.17, maven-surefire-plugin 3.7.0.

## Design docs implemented

`docs/design/entity-keys.md` (steps 1 to 3), `docs/design/crypto.md` sections 7 and 7a, `docs/design/syslog-and-metrics.md`,
`docs/design/images.md`, `docs/design/sftp.md`, `docs/design/smtp-proxy.md`, `docs/design/jobs.md`.

## Database schemas

| Module | Version | New |
|---|---|---|
| fields | **4** | `V4__fields_wrap_key.sql` (see "Old key versions" above). Stop 1.3.x instances first |
| jobs | **1** (new) | `V1__jobs.sql` in `db/platform/jobs`, run by the app's schema step; `docs/install/jobs.md` |
| others | as in 1.3.0 | licensing 2, identity 6, erase log 3, integration 3, model governance 5, notifications 1 |
