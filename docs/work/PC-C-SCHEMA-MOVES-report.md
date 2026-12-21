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

## 6. Fields (`platform-fields`)

- `FieldSchema.verify` now runs on `SchemaCheck`; the codes, `FieldSchemaException`, the public constants, the
  per-table rights and the grant words stay.
- The trigram index `fld_value_partial` is not part of `verify`: `PostgresValueStore` looks for it itself when it
  searches (prefix search without it), so it does not use `.optionalIndex` here; nothing changes there.
- The same two texts change as for licensing, and `FLD_CHECK_FAILED` no longer carries the driver's exception; the
  package-private cause constructor is gone. Its release-note line goes into the next release's notes.
- Tests first: `FieldSchemaTest.eachRefusalSaysWhatIsWrongAndWhatToDo`, `aFailedCheckCarriesNoDriverException`, and
  the two texts the module already pinned, updated. On the old code 4 failed for exactly those reasons; 7/7 on the new.
- `platform-fields` now depends on `platform-database`.
- Green locally: fields, erase log (its case-fields handler), setup, app check (`FailureReportsTest`,
  `FlywayRunsTest`, `StableApiTest`, `StableNamesTest`), catalogue, guard.

## Still to move

Identity, fields (A looks), notifications (D looks), licensing, model governance, erase log (A or E looks).
