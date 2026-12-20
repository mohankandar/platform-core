# The app's database connection — install guide for IT

**Needs:** Spring Boot 4.2 and Java 21 in the app (`docs/design/platform-baseline.md`), PostgreSQL.

Everything the app stores goes to its PostgreSQL database. Two rules hold for every connection the app opens (module
`platform-database-spring`), and the first one also for the setup command and the licence command:

1. **A database on another machine is reached only over TLS that checks the server**: `sslmode=verify-full`, with the
   certificate authority that signed the database's certificate in `sslrootcert` (without it the driver reads
   `.postgresql/root.crt` in the home folder of the user the app runs as, and refuses to connect when it is missing). Anything weaker can be read or
   redirected on the way. A database on this machine (`localhost`, `127.x.x.x`, `::1`) never leaves it and needs no
   TLS. There is no setting that allows less.
2. **Every connection carries time limits**: a statement that runs too long, a transaction left open and idle, and a
   connection that gets no answer. Without them one slow query or one stuck process holds a connection for ever, and
   a few of those stop the app's work and its screens. A cut statement fails its own transaction only; the app's
   normal retry or failure path takes over.

A refused address or limit stops the start with one line that names its code (below) and what to change; the
address itself is never printed, because it can name internal hosts.

## 1. The address

```
spring.datasource.url=jdbc:postgresql://db01.corp.example:5432/app?sslmode=verify-full&sslrootcert=/etc/app/db-ca.pem
```

- **Several hosts** (a primary and stand-bys) go before the path, separated by commas:
  `jdbc:postgresql://db01:5432,db02:5432/app?targetServerType=primary&sslmode=verify-full&sslrootcert=…`.
- The driver takes the **last** `sslmode` in the address, so the last one must be `verify-full`. It reads the name
  only exactly as `sslmode`: `SSLMODE` or ` sslmode` would be ignored (the driver then checks nothing), so any other
  spelling is refused (`DATABASE_PARAMETER_MISSPELT`). The same holds for the pool properties `options` and
  `socketTimeout`.
- **Refused anywhere** (in the address or as a pool driver property): `sslfactory` and `sslhostnameverifier`, which
  replace the driver's own check of the server, and `socketFactory`, which replaces the connection itself.
- **Refused anywhere** (in the address or as a pool driver property): `host`, `PGHOST`, `port`, `PGPORT`, `service`,
  `servicefile` and `PGSERVICEFILE`, case ignored. The driver connects to the host they name instead of the one
  before the path, and with no host before the path it takes `PGHOST` from the driver properties, so `localhost`
  would mean nothing. Write the host and port before the path instead.
- **Refused in the address**: `options` and `socketTimeout`, which would replace the time limits. A schema goes in
  as `currentSchema=<name>`.
- The host name in the certificate must be the one in the address (`verify-full` checks it). Do not reach the
  database through a name in the hosts file that the certificate does not carry.

The setup command (`PLATFORM_SETUP_DB_URL`, `docs/install/setup.md`) and the licence command (`--jdbc-url`,
`docs/install/licensing.md`) apply rule 1 to their own address before they connect: setup stops with
`SETUP_DB_ADDRESS_REFUSED`, the licence command with exit code 2, each followed by the code below.

## 2. The time limits (`platform.database.*`)

| Property | Default and longest | |
|---|---|---|
| `platform.database.statement-timeout` | `120s` | longest a statement may run |
| `platform.database.idle-in-transaction-timeout` | `600s` | longest a transaction may sit open and idle |
| `platform.database.socket-timeout` | `150s` | longest the connection waits for an answer; must be above `statement-timeout` |

- Whole seconds above 0; a bare number is seconds. **Shorter is allowed, longer is not**, and no limit is not a
  choice.
- The connection waits longer than the statement limit, so the database cuts a long statement first and its own log
  says which statement and why.
- A longer limit for **one known long statement** is set by the app inside that statement's own transaction
  (`SET LOCAL statement_timeout = …`), never for the whole pool.
- The limits go onto the pool's driver (`options` and `socketTimeout`). A pool setting that sets them differently is
  refused, not overwritten: `spring.datasource.hikari.data-source-properties.options` or `.socketTimeout`, and a
  `spring.datasource.hikari.connection-init-sql` that sets `statement_timeout` or
  `idle_in_transaction_session_timeout`.
- **A connection pooler** between the app and the database (PgBouncer in transaction mode, for example) may not pass
  the `options` startup parameter on. Then set the same limits on the database role the app signs in with
  (`ALTER ROLE app_user SET statement_timeout = '120s'`, and the same for `idle_in_transaction_session_timeout`); the
  socket limit stays on the app.

## 3. The pools it covers

Every Hikari pool of the app: the one Spring Boot makes from `spring.datasource.*`, and any the app makes itself,
before it opens its first connection. An app that starts its own pool before Spring has finished (a pool built from a
`HikariConfig`) gives it the limits itself, with `DatabaseTimeLimits.driverProperties()` and
`DatabaseAddress.check(url)` from `platform-database`; otherwise it stops with `DATABASE_POOL_STARTED`. A pool
inside another `DataSource` (a tracing or proxy wrapper that answers `unwrap`) is checked and given its
limits the same way. A `DataSource` of another kind is named once in the log as one the module cannot check.

## 4. Codes

| Code | What happened | What to do |
|---|---|---|
| `DATABASE_NOT_POSTGRESQL` | The address is not a `jdbc:postgresql:` address | Give `jdbc:postgresql://<host>:<port>/<database>` |
| `DATABASE_TLS_REQUIRED` | The database is on another machine without `sslmode=verify-full` | Add `sslmode=verify-full`, and `sslrootcert=<CA file>` unless the driver's default file holds the CA (section 1) |
| `DATABASE_SERVER_CHECK_REPLACED` | `sslfactory`, `sslhostnameverifier` or `socketFactory` is set | Remove it: with `verify-full` the driver checks the server |
| `DATABASE_HOST_IN_PARAMETERS` | A parameter or a driver property names the host, port or a service entry | Remove it and write the host and port before the path |
| `DATABASE_TIME_LIMIT_INVALID` | A limit is missing, not whole seconds above 0, or longer than the platform's | Use whole seconds up to the longest (section 2) |
| `DATABASE_TIME_LIMITS_OUT_OF_ORDER` | `socket-timeout` is not above `statement-timeout` | Make `socket-timeout` the longer one |
| `DATABASE_TIME_LIMITS_REPLACED` | The address or a pool setting would replace the limits | Remove that setting; use `platform.database.*` |
| `DATABASE_POOL_STARTED` | A pool was already running before its limits could be set | Build it with `DatabaseTimeLimits.driverProperties()` (section 3) |
| `DATABASE_POOL_ADDRESS_UNKNOWN` | A pool has no JDBC address to check | Give it a `jdbc:postgresql:` URL instead of a data source class |
| `DATABASE_PARAMETER_MISSPELT` | `sslmode`, `options` or `socketTimeout` is spelt another way, which the driver ignores | Write the name exactly so |

The full texts are in the error catalogue (`docs/errors/platform-error-codes.md`).

