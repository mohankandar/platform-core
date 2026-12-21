# platform-core 1.4.0

**Not released yet.** Notes collected while the round is open.

**Requires Spring Boot 4.2 and Java 21.** A minor release on 1.3.0.

**No other product's name or behaviour in code.**

## Behaviour change

Three security fixes change what an app does after the upgrade, as exceptions to "new settings keep today's behaviour".

| Module | Before | Now | To get the old behaviour |
|---|---|---|---|
| `platform-notifications-spring` | An app with approval types and no `ApproverCheck` bean used the recipient list as the approver list, so a person whose approver role was taken away could still decide | It does not start: `NOTIF_APPROVER_CHECK_MISSING`. Define an `ApproverCheck` | `platform.notifications.approvals.recipients-are-approvers=true` (a warning at each start) |
| `platform-monitoring-spring` | The support bundle held the settings of every imported config file whose name did not look secret | Only the app's own `application*` files in the default places, the command line and `spring.application.json`. The names of the rest are listed in `configuration-left-out.txt` | Name each file: `platform.monitoring.support-bundle.include-imports=extra.yml` |
| `platform-setup`, `platform-licensing` (licence command) | The setup command and the licence command connected to a database on another machine without TLS, or with TLS that does not check the server | They refuse it before connecting: `SETUP_DB_ADDRESS_REFUSED` / exit code 2, with `DATABASE_TLS_REQUIRED`. A database on another machine needs `sslmode=verify-full` and `sslrootcert` in the address. A host, service or `sslfactory` parameter in the address is refused too (`docs/install/database.md`) | None: the database rule has no switch |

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

## Also changed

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
- `platform-integration-spring`: with `platform-jobs-spring` in the app, the background work runs as the jobs
  `integration.callbacks`, `integration.credentials` and `integration.purge` in place of the integration worker's own
  thread. **Callbacks now pause after a database restore** (until the erase replay) **and once the licence's grace period
  has ended**, and go out when the gate opens. The two one-instance jobs need the jobs table. Without platform-jobs-spring
  nothing changes. `docs/install/integration.md` section 1.
- Build only: GreenMail 2.1.17, maven-surefire-plugin 3.7.0.
