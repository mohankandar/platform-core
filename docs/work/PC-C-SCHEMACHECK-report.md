# PC-C-SCHEMACHECK report: `SchemaCheck` in platform-database

## What it is

`com.documentplatform.database.schema.SchemaCheck`, the shape of the seven `*Schema.verify` start-up checks (erase log,
fields, identity, integration, licensing, model governance, notifications) in one class, so that a new module
(`platform-jobs` first, for `job_lease`) does not write an eighth copy. Shape agreed with E in QUEUE-E before the tests.

```java
SchemaCheck.of("Job tables", "job_schema_version", 1, codes)
        .table("job_lease", "SELECT", "INSERT", "UPDATE")
        .function("job_purge(integer)", "EXECUTE")      // optional
        .optionalIndex("job_lease_due")                  // optional
        .runStep("run the jobs schema step (…)")
        .grants("…")                                     // optional; default built from the rights
        .dmlOnly()                                       // optional
        .verify(dataSource);                             // Result, or throws SchemaCheck.Failed
```

- `Codes` takes the module's own seven codes (tables missing, version unknown, older, newer, tables incomplete,
  privileges missing, check failed); no code name changes when a module moves onto it.
- `Failed extends RuntimeException implements HasPlatformCode`; a module that keeps its own exception wraps it.
- The steps and their order are IntegrationSchema's (and identity's and fields', step for step, A's look), and so are
  its message texts. Five modules (identity, fields, licensing, model governance, notifications) word two messages
  differently today: "none of the … tables exist" and "… tables incomplete at version N, missing: …". When they move,
  they take SchemaCheck's words, which name the tables: "… missing (expected version N): t1, t2 do not exist …" and
  "… missing at version N: t1, t2; …". The codes stay; no test of theirs asserts these texts (checked).
- `Failed` carries no cause. The six modules pass the `SQLException` on today, and a driver message can name the
  host, port and login, which Spring Boot prints at a failed start. So that changes for the better when each module
  moves: CHECK_FAILED gives the SQL state only. A function counts as a table
  for "incomplete" and "lacks", as model governance does now.
- `Result`: `missingOptionalIndexes()` (the fields module's trigram index), `ownedTables()` and `mayCreateInSchema()`
  (only with `.dmlOnly()`, so monitoring's `MON_DB_USER_TOO_POWERFUL` can come from it), `userTooPowerful()`.
  `mayCreateInSchema()` is true for a user that owns nothing but has CREATE on the schema (E's point c).
- Declarations are checked when they are made (lower-case unquoted names, known rights), and each returns a new check,
  so a module may keep one in a constant. Postgres only; no new main dependency (testcontainers in test scope).

## Tests

`SchemaCheckTest`, 18 tests on a throwaway PostgreSQL 16 (made-up `tst_` tables): each refusal with its full message,
the order (the version before a missing table, SELECT on the version table before reading it), function absent vs
no EXECUTE, optional index listed and never refused, the DML-only facts for the owner, a DML-only user and a user with
CREATE but no table, a superuser (owns every table), check failed with the SQL state only and no cause, no message naming host, port, login or password (E's
point b), and wrong declarations.

Green locally: `SchemaCheckTest` 17, catalogue (`com.documentplatform.errors.**`), `StableApiTest` (API record
written: 33 lines), `NoProductNamesGuardTest`.

## Not in this item

Moving the seven modules onto it, each with its owner (design chat 19:23). Each move is small: its `verify` becomes
one declaration, and its tests stay as they are (codes and refusal order); the two wordings above change.
