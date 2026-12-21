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

## 3. Erase log (`platform-erase-log`)

- `EraseLogSchema.verify` now runs on `SchemaCheck`; the codes, `EraseLogSchemaException`, the public constants and
  the grant words stay. It already gave no cause.
- The first module with one table, which showed a bug in `SchemaCheck`: "erl_position do not exist". Fixed there for
  every module with one table missing ("does not exist"; `job_lease` too), with
  `SchemaCheckTest.oneMissingTableIsNamedInTheSingular`, which failed before the fix. This fixes a wrong text; it
  adds no option.
- One text changes, as planned: "Erase log table erl_position missing at version N; …" becomes "Erase log table
  missing at version N: erl_position; …". Release note line added.
- Tests first: `EraseLogSchemaTest.eachRefusalSaysWhatIsWrongAndWhatToDo` (seven full texts) and no cause on
  CHECK_FAILED. On the old code only the planned text failed.
- `platform-erase-log` now depends on `platform-database`.
- Green locally: SchemaCheck (19), erase log, erase-log-spring, app check (`FailureReportsTest`, `FlywayRunsTest`,
  `StableApiTest`, `StableNamesTest`), catalogue, guard.

## Still to move

Identity, fields (A looks), notifications (D looks), licensing, model governance, erase log (A or E looks).
