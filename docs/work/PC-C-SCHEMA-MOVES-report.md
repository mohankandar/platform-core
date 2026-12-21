# PC-C-SCHEMA-MOVES report: the seven start-up table checks on `SchemaCheck`

One PR per module. Codes, exceptions and public constants stay. Each module's `verify` becomes one `SchemaCheck`
declaration, and a `SchemaCheck.Failed` is turned into the module's own exception with the same code and message.
Before each move, a test pins the full text of every refusal; it must pass on the old code and on the new one, except
for the two wordings that change on purpose (`docs/work/PC-C-SCHEMACHECK-report.md`).

## 1. Integration (`platform-integration`)

- `IntegrationSchema.verify` now runs on `SchemaCheck`. Its own grant words stay, through `.grants(...)`. It
  already gave no cause and SchemaCheck's wording, so no text changes here.
- `platform-integration` now depends on `platform-database`, which depends only on `platform-errors`.
- Test first: `PostgresIntegrationStoreTest.eachRefusalSaysWhatIsWrongAndWhatToDo`, the seven full texts with their
  code prefix. Green on the old code, then on the new one, along with the module's other schema tests.
- Green locally: integration (`PostgresIntegrationStoreTest`, `PostgresCredentialsAndCallbacksTest`), -spring
  (`IntegrationWiringTest`), app check (`FailureReportsTest`, `FlywayRunsTest`, `StableApiTest`), catalogue, guard.

## 5. Notifications (`platform-notifications`)

- `NotificationSchema.verify` now runs on `SchemaCheck`; the codes (unprefixed `Problem`: `TABLES_MISSING` …),
  `NotificationSchemaException`, the public constants, the run-step words and the grant words stay.
- The same two texts change as for licensing (the missing tables named; "missing at version 1: …"), and
  `CHECK_FAILED` no longer carries the driver's exception. The exception's cause constructor (package-private)
  is gone. Its release-note line goes into the next release's notes (1.4.0 is being released).
- Tests first, in platform-notifications-spring where the module's schema tests are: `StartupSchemaCheckTest`'s two
  pinned texts updated, and `NotificationSchemaTextsTest` (the texts that test did not pin in full, and no cause).
  On the old code 3 failed for exactly those reasons; 11/11 on the new.
- `platform-notifications` now depends on `platform-database`.
- Green locally: notifications, notifications-spring, licensing-spring, app check (`FailureReportsTest`,
  `FlywayRunsTest`, `StableApiTest`, `StableNamesTest`), catalogue, guard.

## Still to move

Identity, fields (A looks), notifications (D looks), licensing, model governance, erase log (A or E looks).
