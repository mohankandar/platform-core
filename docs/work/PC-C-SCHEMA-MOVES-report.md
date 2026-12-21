# PC-C-SCHEMA-MOVES report: the seven start-up table checks on `SchemaCheck`

One PR per module. Codes, exceptions and public constants stay. Each module's `verify` becomes one `SchemaCheck`
declaration, and a `SchemaCheck.Failed` is turned into the module's own exception with the same code and message.
Before each move, a test pins the full text of every refusal; it must pass on the old code and on the new one, except
for the two wordings that change on purpose (`docs/work/PC-C-SCHEMACHECK-report.md`).

## 1. Integration (`platform-integration`)

- `IntegrationSchema.verify` now runs on `SchemaCheck`. Its own grant words stay, through `.grants(...)`. It
  already gave no cause and SchemaCheck's wording, so no text changes here.
- `platform-integration` now depends on `platform-database`, which depends only on `platform-errors`.
- Merged as #129.
- Test first: `PostgresIntegrationStoreTest.eachRefusalSaysWhatIsWrongAndWhatToDo`, the seven full texts with their
  code prefix. Green on the old code, then on the new one, along with the module's other schema tests.
- Green locally: integration (`PostgresIntegrationStoreTest`, `PostgresCredentialsAndCallbacksTest`), -spring
  (`IntegrationWiringTest`), app check (`FailureReportsTest`, `FlywayRunsTest`, `StableApiTest`), catalogue, guard.

## 2. Licensing (`platform-licensing`)

- `LicensingSchema.verify` now runs on `SchemaCheck`; the codes, `LicensingSchemaException` and the grant words
  ("as the licensing install guide lists") stay, and so do the per-table rights (`FEWER_RIGHTS`).
- Two texts take SchemaCheck's wording, as planned: "none of the lic_ tables exist" becomes the list of the missing
  tables, and "incomplete at version 2, missing: t" becomes "missing at version 2: t".
- A failed check no longer carries the driver's exception. The old code's cause carried the made-up host and login of
  the test's failing connection, so the new test `aFailedCheckCarriesNoDriverException` proves the gap is closed.
  The exception's cause constructor (package-private) is gone.
- Tests first: `PostgresStoresTest.eachRefusalSaysWhatIsWrongAndWhatToDo` (seven full texts) and
  `aFailedCheckCarriesNoDriverException`, with `schemaCheckCodes`' one text updated. On the old code 3 failed for
  exactly those reasons; on the new, 18/18.
- Texts that IT or tests read elsewhere: `LicenceCommandTest` checked the old "incomplete" start (now the new one).
  So A's look on #128 was not quite right that no test pins these texts: identity (`IdentitySchemaTest`), fields
  (`FieldSchemaTest`) and notifications (`StartupSchemaCheckTest`) also pin the "incomplete" text, and each move
  updates its own.
- Green locally: licensing, licensing-issue (licence command), licensing-spring, setup, monitoring-spring's built-in
  checks, app check (`FailureReportsTest`, `FlywayRunsTest`, `StableApiTest`, `StableNamesTest`), catalogue, guard.

## Still to move

Identity, fields, model governance (A looks), notifications (D looks), erase log (E looks).
