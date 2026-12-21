# PC-C-ITEM3 report · 1.4.0 item 3: database TLS rule and time limits

Done in pull request #111, merged into `next` (merge commit `554c24b`). The report comes in #121, because #111 merged
before the report rule.

## Done

- New modules `platform-database` and `platform-database-spring`, in the BOM, moved in from an app:
  - The TLS rule: a database on another machine is reached only over `sslmode=verify-full`.
  - Every Hikari pool of the app is checked, including one wrapped inside another DataSource.
  - Time limits for every pool: `platform.database.statement-timeout`, `idle-in-transaction-timeout` and
    `socket-timeout`. A shorter limit is allowed, a longer one stops the start.
- Refused wherever they are given (in the address or as a pool driver property):
  - the parameters that name the server (`host`, `port`, `service` and their `PG` forms);
  - those that replace the driver's own check of the server or the connection (`sslfactory`, `sslhostnameverifier`,
    `socketFactory`);
  - any other spelling of `sslmode` or of the limit names (`DATABASE_PARAMETER_MISSPELT`).
- The setup command and the licence command refuse a remote database without verified TLS, before they connect.
- `DATABASE_*` codes, the catalogue, the API record, `docs/install/database.md`, and the setup and licensing guides.

## Proofs

- The driver was probed (PostgreSQL JDBC 42.7.14, HikariCP 7.1.0):
  - Parameter names are read exactly: case and spaces count.
  - Values are URL-decoded, and the mode's case is ignored.
  - `host` and `PGHOST` in the parameters replace the address's own host.
  - With no host in the address, a `PGHOST` pool property is used, and the pool reached the other address.
  - The rule follows each of these. Tests that went red before each fix: 3 in `platform-database` and 2 in
    `-spring`.
- Tests: `DatabaseAddressTest` 20 and `DatabaseWiringTest` 15, plus the setup command, the licence command, the
  catalogue, the API record, the app check (each module alone and all together) and the product-name guard.
- Looks:
  - A looked at the first version: one must (a host given as a pool property) and two shoulds, all done.
  - A passed the fix commits.
  - verify was green on each head; the last was `987c9e4`, before the merge.

## Left for later

- The app's switch-over from its own settings to `platform.database.*` waits for the 1.4.0 release.

No other product's name or behaviour in code.
