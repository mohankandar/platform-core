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

## 4. Identity (`platform-identity-jdbc`)

- `IdentitySchema.verify` now runs on `SchemaCheck`; the codes, `IdentitySchemaException`, the public constants
  (`TABLES`, `INSERT_ONLY_TABLES`, …), the per-table rights and the grant words stay.
- The same two texts change as for licensing (the missing tables named; "missing at version N: …"), and
  `IDN_CHECK_FAILED` no longer carries the driver's exception (the old cause carried the test's made-up host and
  login). The exception's cause constructor (package-private) is gone. Release note line added.
- Tests first: `IdentitySchemaTest.eachRefusalSaysWhatIsWrongAndWhatToDo`, `aFailedCheckCarriesNoDriverException`,
  and the two texts the module already pinned, updated. On the old code 4 failed for exactly those reasons; 6/6 on
  the new.
- `platform-identity-jdbc` names `platform-database` as its own dependency (it came through licensing before).
- Green locally: identity-jdbc, identity-spring, setup, app check (`FailureReportsTest`, `FlywayRunsTest`,
  `StableApiTest`, `StableNamesTest`), catalogue, guard.

## Still to move

Identity, fields (A looks), notifications (D looks), licensing, model governance, erase log (A or E looks).
