# Shared job helpers (design note, release 1.6.0)

Status: approved 20 Dec 2026 (design chat 19:23: questions 1, 2, 3, 5 and 6 as recommended; question 4: `SchemaCheck`
goes in `platform-database`, built by C, shape agreed between C and E at 19:25 / 19:32). The two gaps of section 8 are
defect D-045. Changes while building are marked **(built)**.

The platform modules run background work in each app instance: purges, review notices, chain checks, callbacks,
certificate switches, licence notices. The apps run several instances on one database. Today every worker builds its
own thread, catches and logs its own failures, and is made safe with several instances by what it does: claimed rows,
unique keys, plain deletes. That works, but it has three costs:

- a daily job runs once a day **on every instance**: each runs the erase log's full chain check, each purges, each
  checks the licence notices;
- nothing stops a job while the app is not ready to take work. Only the erase log's own worker reads the erase guard;
  the callbacks and the notifications keep sending after a restored database is detected;
- seven `*Schema.verify` classes repeat the same 80 lines with their own codes.

`platform-jobs` gives the three shared pieces: **`RunOnce`** (a job runs on one instance at a time, with its last run
recorded), the **work gate** (a job stops taking new work while the app may not), and **`SchemaCheck`** (the shared
shape of the start-up table check). Moving the existing modules onto it is later work, with each module's owner
(section 8).

It never logs or stores work content: job names, instance IDs, times, counts and codes only.

## 1. Modules

| Module | What | Depends on |
|---|---|---|
| `platform-jobs` (new) | plain Java, no Spring, package `com.documentplatform.jobs`: `Job`, `JobRunner`, `RunOnce`, `JobLeases` (port) with `jdbc.PostgresJobLeases`, `WorkGate`, `JobCode` (`JOB_*`); SQL `db/platform/jobs`, history table `job_schema_history`, startup check `jdbc.JobSchema.verify` (on `platform-database`'s `SchemaCheck`); `monitoring.JobChecks` | `platform-errors`, `platform-database` (`SchemaCheck`); `platform-monitoring` optional (the checks) |
| `platform-jobs-testkit` (new) | `InMemoryJobLeases` (same rules as Postgres, a settable clock, `expire(name)`), `ManualGate`, `RecordingJob`; holds the module's tests, Postgres in a throwaway container | test scope only |
| `platform-jobs-spring` (new) | `platform.jobs.*` (`enabled`, `instance-id`, `jobs.<name>.every|lease|gated`), `JobSchema.verify` then `PostgresJobLeases` on the app's DataSource (or the app's `JobLeases`), one `JobRunner` (a `SmartLifecycle`) for the app's `Job` beans, the `WorkGate` from the conditions found (section 4), one `DependencyCheck` per job, meters | `platform-jobs`; `platform-erase-log`, `platform-licensing`, `platform-monitoring`, Micrometer all optional |

A Spring module is needed: every worker today is Spring-wired, and the gate is built from beans of other modules.
The three new modules go into the root module list and the BOM.

**Libraries:** none. The JDK's `ScheduledExecutorService` and plain JDBC, as every worker uses today.

## 2. `RunOnce`: one instance at a time

### Question A, advisory lock or lease row: **lease row (recommended)**

| | Postgres advisory lock | Lease row (`job_lease`) |
|---|---|---|
| One at a time | yes, while the session holds it | yes, while the lease is current |
| Remembers the last run | no: a daily job still runs on every instance, one after the other | yes: `next_due` is shared, so a daily job runs once a day per installation |
| Connection | one pooled connection held for the whole run (`pg_try_advisory_lock`), or only one transaction (`_xact_`): a job that commits in batches cannot use it | none held: claim, renew and release are short statements |
| Behind a pooler in transaction mode | session locks are lost or leak between clients | works |
| An instance that dies | the lock goes with the session, at once | the lease ends after `lease` (default 5 min); another instance takes it then |
| Visible to IT | `pg_locks`, by a number | a row with the job's name, holder, times and last outcome |
| Needs a table | no | yes: `job_lease`, through the schema step like every other module |

The lease row is chosen for the second line: the duplicate daily runs are the main cost today, and an advisory lock
does not remove them. The slower takeover after a crash (up to `lease`) is harmless for jobs that are safe twice,
which every platform job already is and stays (section 2.3).

### 2.1 The table

```sql
create table job_lease (
  name          text primary key,          -- [a-z0-9.-]{1,64}, e.g. modelgov.purge
  holder        text,                      -- instance ID, null when free
  fence         bigint not null default 0, -- grows by one at every claim
  lease_until   timestamptz,
  next_due      timestamptz not null,
  last_started  timestamptz,
  last_finished timestamptz,
  last_outcome  text,                      -- OK, FAILED, LEASE_LOST, SKIPPED_GATE
  last_code     text                       -- a PlatformCode name, never a message
);
```

The DML-only app user gets `SELECT, INSERT, UPDATE` (no DELETE: a job's row is left when the job is removed; one row
per job name is all it ever holds). **All times are the database's** (`now()`), never the instance's clock, so clock
drift between instances cannot give two holders.

### 2.2 The cycle (one statement each)

1. **Claim**, when the instance's timer fires:
   `update job_lease set holder = ?, fence = fence + 1, lease_until = now() + ?, last_started = now()
   where name = ? and next_due <= now() and (holder is null or lease_until < now()) returning fence`.
   No row back means the job is not due, or another instance holds it: nothing to do. The row is made on first use
   with `insert … on conflict do nothing` and `next_due = now()`.
2. **Renew**, every `lease / 3` while the job runs, on the runner's thread (not the job's):
   `… set lease_until = now() + ? where name = ? and holder = ? and fence = ?`. No row means the lease was lost.
3. **Finish**: `… set holder = null, lease_until = null, last_finished = now(), last_outcome = ?, last_code = ?,
   next_due = ? where name = ? and holder = ? and fence = ?`. `next_due` is the time of the claim plus `every`, so a
   slow run does not shift the schedule.

The **fence** is handed to the job (`JobContext.fence()`, `stillHeld()`). A job that writes in batches checks
`stillHeld()` between batches and stops when it returns false; a job may also store the fence with what it writes,
for stores that want to refuse an older holder. A lost lease is `JOB_LEASE_LOST`, logged once; the job's own
work stays safe twice (2.3), so the next holder finishes it.

### 2.3 What `RunOnce` does not promise

It is **at most one holder at a time while the database answers**, not exactly once. A job that took longer than its
lease while its renew could not reach the database may overlap the next holder for a moment. So every job keeps the
rule it has today: safe to run twice. `RunOnce` removes the waste, not the need for that rule. Row claims (`FOR
UPDATE SKIP LOCKED` in the two outboxes) stay as they are: they share work between instances, which a whole-job lease
would stop.

### 2.4 Per instance

Some work must run on every instance: the erase guard's recheck (each instance blocks and unblocks itself), the
notification sender (woken by its own publishes), the monitoring checks. A `Job` says which it is:
`Job.Scope.ONE_INSTANCE` (through `RunOnce`) or `Job.Scope.EVERY_INSTANCE` (the same runner, timer, gate, logging and
check, no lease).

## 3. The runner

### Question B, plain Java or Spring's scheduler: **plain Java, wired by Spring (recommended)**

`JobRunner` (plain Java) owns one `ScheduledExecutorService` with daemon threads named `platform-job-<name>`, one
thread per job, so a slow job never delays another. Spring's `TaskScheduler` and `@Scheduled` are not used: the app's
own scheduler settings (pool size, error handler) would then decide our jobs' behaviour, the plain modules could not
use the runner, and a test could not drive it with a `Clock`. `platform-jobs-spring` wraps it in a `SmartLifecycle`
(started after the context, stopped before the DataSource closes).

```java
public interface Job {
    String name();                      // [a-z0-9.-]{1,64}, unique in the app
    Duration every();                   // 1 s .. 7 days
    Scope scope();                      // ONE_INSTANCE or EVERY_INSTANCE
    default Set<String> gatedBy() { return WorkGate.ALL; } // the conditions that pause it; Set.of() for none
    void run(JobContext context) throws Exception;
}
```

- Each run: interrupt flag and gate checked, lease claimed (one instance) or not, `run`, lease finished.
- A `run` that throws is `JOB_FAILED` with the exception's own code (`HasPlatformCode.codeOf`) or none; logged
  **once** with the code and the reference, again when it works, never the exception's text (as the workers do now).
- A run past `lease` with the database answering keeps its lease (renewed); a run that has not finished within
  `every × 3` of its due time is reported overdue on its check (section 5), never killed: an interrupt is sent only on
  stop.
- **Stop**: no new runs; a running job is interrupted after `stop-grace` (default 10 s) and its lease released if
  the database answers, else it ends by itself.
- First run: `min(every, 1 min)` after start, with up to 10 % jitter so instances started together do not all try at
  once.

## 4. The work gate

`WorkGate` answers one question before each run, and as often as a job asks during one: may new work start?

```java
public interface WorkGate {
    Decision check();                   // for the whole app
    Decision check(UUID entity);        // for one entity: the app-wide conditions, then the entity's
}
public record Decision(boolean open, String condition, PlatformCode code) { }
```

It is built from **conditions**, each named, each answering open or closed with its own module's code. Built in
`platform-jobs-spring` from the beans the app has (optional dependencies, as the monitoring checks are built):

| Condition | From | Closed when | Code |
|---|---|---|---|
| `erase-log` | `EraseGuard` | a restore is detected and not replayed, or the log is unreachable | the guard's own (`ERASE_LOG_RESTORE_DETECTED`, …) |
| `licence` | `LicenceService` | `LicenceState.intakeAllowed()` is false (not started, grace over) | the state's code |
| `entity-keys` | the app's `WorkGate.EntityCondition` bean | the entity has no wrapping key | `CRYPTO_KEY_MISSING` |
| the app's own | any `WorkGate.Condition` bean | the app says so | the app's |

**(built)** A decision also carries a `reason`, a fixed word: the licence has no code for "intake stopped", so its
condition is closed with the state's name (`NOT_STARTED`, `EXPIRED_GRACE_OVER`) and no code; a condition that throws
is closed with its exception's code and the reason `CHECK_FAILED`. One object may be both a `Condition` and an
`EntityCondition` under one name.

Entity keys come from the app or from crypto's owner, not from `platform-jobs`: per-entity keys are work in progress
in crypto, and the gate should not depend on its internals. Once crypto offers a public "has key" call, crypto-spring
can supply the condition.

- A decision is cached per condition (and entity) for `gate-cache` (default 30 s), so a job asking per item does not
  call the key service per item. A change from open to closed or back is logged once (INFO `JOB_GATE_CLOSED` /
  `JOB_GATE_OPEN`, with the condition and its code).
- A gated run that finds the gate closed is **skipped**, not failed: `last_outcome = SKIPPED_GATE`, `next_due`
  kept, so it runs as soon as the gate opens. A job asks `context.gate().check(entity)` between items itself and skips
  that entity's items.
- Viewing and export are never gated: the licence rule says they continue. A job only gates **new** work; a purge, a
  chain check or the erase guard's own recheck declare `gatedBy = Set.of()`.
- The app can use the same `WorkGate` bean for its own intake (an upload endpoint, a poll pass). It does not replace
  readiness: the erase log keeps its OUT_OF_SERVICE health.

## 5. Monitoring

### Question C, how a job reports: **one check per job, never required, never readiness (recommended)**

`monitoring.JobChecks` gives one `DependencyCheck` per job, `job:<name>`, from the lease row (one instance jobs, so
every instance shows the same) or the runner (every instance jobs):

- WORKING: the last run finished OK, or was skipped by a closed gate (the condition's own check already reports it;
  one alarm per cause). Details: last finished, outcome, next due.
- HAVING_PROBLEMS: the last run failed (`JOB_FAILED` with the job's code), its lease was lost, or no run finished
  within `every × 3` after it was due (`JOB_OVERDUE`).
- DOWN: the lease table cannot be read (`JOB_STORE_FAILED`).

Never required at start-up and never in readiness: a late purge must not take an instance out of the load balancer.
Meters (Micrometer optional): `platform.job.runs{job,outcome}` and `platform.job.duration{job}`; `job` is a fixed
name, so the metrics rules (section 6 of `syslog-and-metrics.md`) never limit it. Syslog's `send.check-changes` sends a
check change on like any other.

## 6. `SchemaCheck`: the shared start-up table check

The seven checks (`EraseLogSchema`, `FieldSchema`, `IdentitySchema`, `IntegrationSchema`, `LicensingSchema`,
`ModelGovSchema`, `NotificationSchema`) do the same steps in the same order, with their own codes and words:

1. the version table exists, else "tables missing" (none of the tables) or "version unknown" (some);
2. its highest version is readable, else "version unknown";
3. older or newer than the code expects;
4. every table exists at that version, else "tables incomplete";
5. the app's user has each table's rights (`has_table_privilege`), else "privileges missing", naming the grants;
6. extras: `EXECUTE` on a function (model governance: `.function(signature, "EXECUTE")`), an optional index
   (fields: `.optionalIndex(name)`, a note when missing);
7. any SQL failure is "could not be checked", with the SQL state only.

```java
SchemaCheck.of("Integration tables", "int_schema_version", 3, codes)
        .table("int_integration", "SELECT", "INSERT", "UPDATE")
        .table("int_integration_version", "SELECT", "INSERT")
        .runStep("run the schema step (location db/platform/integration, history table int_schema_history)")
        .verify(dataSource);   // throws SchemaCheck.Failed(code, message): the module wraps it in its own exception
```

- `codes` is a record of the module's seven existing `PlatformCode`s (`SchemaCheck.Codes`), so **no code name
  changes** and each module keeps its own exception class (`HasPlatformCode`, failure analyzer, catalogue checks).
- The messages keep today's form; the module's label and run step are its own words.
- **DML-only user (new, optional per module):** `.dmlOnly()` adds the warning `monitoring` already gives
  (`MON_DB_USER_TOO_POWERFUL`): the user owns a checked table or may create objects in the schema. A warning in the
  log, never a refusal, as today.
- Postgres only (`to_regclass`, `has_table_privilege`), as every check is today.

### Question D, where `SchemaCheck` lives: **`platform-database`, package `com.documentplatform.database.schema`**

Decided by the design chat (19:23): `platform-database`, built by C. The shape agreed with C: `SchemaCheck.of(label,
versionTable, version, codes)`, `.table(name, rights…)`, `.function(signature, "EXECUTE")`, `.optionalIndex(name)`,
`.runStep(text)`, `.grants(text)`, `.dmlOnly()`, `.verify(dataSource)` returning a read-only `Result`
(`missingOptionalIndexes()`, `ownedTables()`, `mayCreateInSchema()`) or throwing `SchemaCheck.Failed` (`HasPlatformCode`)
that the module wraps in its own exception. `platform-database` cannot name monitoring's code, so the caller logs the
DML-only warning with its own code. `platform-jobs` uses it for `job_lease`.

**(built)** `JobSchema.verify` does not ask `.dmlOnly()`: the monitoring module's database check already warns
(`MON_DB_USER_TOO_POWERFUL`) for the app's login, and `platform-jobs` cannot name that code.

## 7. Codes (`JobCode`, `JOB_*`)

| Code | Kind | When |
|---|---|---|
| `JOB_FAILED` | FAILED | a run threw; the job's own code alongside |
| `JOB_LEASE_LOST` | FAILED | the lease could not be renewed or was taken over while the job ran |
| `JOB_OVERDUE` | FAILED | no run finished within `every × 3` after it was due |
| `JOB_STORE_FAILED` | FAILED | the lease table could not be read or written |
| `JOB_GATE_CLOSED` | INFO | a condition closed the gate (the condition and its code named) |
| `JOB_GATE_OPEN` | INFO | it opened again |
| `JOB_NAME_INVALID` | REFUSED | a job's name is not `[a-z0-9.-]{1,64}` or two jobs share it (start-up) |
| `JOB_SETTINGS_INVALID` | REFUSED | `platform.jobs.*` wrong; every problem listed by setting name |
| `JOB_TABLES_MISSING`, `JOB_VERSION_UNKNOWN`, `JOB_VERSION_OLDER`, `JOB_VERSION_NEWER`, `JOB_TABLES_INCOMPLETE`, `JOB_PRIVILEGES_MISSING`, `JOB_CHECK_FAILED` | REFUSED / FAILED | `job_lease` start-up check, the same family as every module's |

Texts in `JobCode.codes.properties`; catalogue regenerated in the same change. **(built)** The Spring module's settings
refusal is `JobsConfigException` (`JOB_SETTINGS_INVALID`, the shape every Spring module's refusal has); the core's
own refusals are `JobException`.

## 8. What the helpers would replace (later, with each owner)

| Module (owner) | Today | With `platform-jobs` |
|---|---|---|
| `platform-erase-log-spring` `EraseLogWorker` | own thread; recheck every `recheck` per instance; full chain check and prune daily on **every** instance; prune skipped while blocked | recheck: EVERY_INSTANCE, not gated; chain check + prune: ONE_INSTANCE daily, its own guard check kept; `EraseGuard` becomes the gate's `erase-log` condition |
| `platform-model-governance-spring` `ModelGovWorker` | own thread; review notices every `every` and daily purge on every instance (safe by once-per-stage notices and the purge function) | two ONE_INSTANCE jobs `modelgov.reviews` (gated), `modelgov.purge` (not gated) |
| `platform-integration-spring` `IntegrationWorker` **(built: the jobs when the app has platform-jobs-spring; the callbacks gated by `erase-log` and `licence`)** | own thread; callbacks due (row lease), certificate switches (numbered changes), daily purge, on every instance; **not stopped by a restore** | `integration.callbacks` EVERY_INSTANCE gated (row claims share the work); `integration.credentials` ONE_INSTANCE; `integration.purge` ONE_INSTANCE daily not gated |
| `platform-licensing-spring` `LicensingNoticeWorker` | own thread; hourly check on every instance (duplicates stopped by the notice log) | `licensing.notices` ONE_INSTANCE, not gated by `licence` (it is what tells people the licence ended) |
| `platform-notifications-spring` `NotificationWorkers` | tick thread and sender thread per instance; outbox claims `FOR UPDATE SKIP LOCKED`; approvals purge daily on every instance; **not stopped by a restore** | tick: `notifications.tick` ONE_INSTANCE gated; approvals purge ONE_INSTANCE daily; the sender stays its own thread (woken by publishes), reading the gate before each batch (built: the tick EVERY_INSTANCE, so its interval of 1 s to 5 min stays as it was, gated by `erase-log` only; the approvals' housekeeping stays inside it, purge before the expiry notices; `docs/work/D-045-report.md` Part 2) |
| `platform-monitoring` `DependencyStatus` | its own scheduler for the checks | **unchanged**: checks run on every instance by design, and the job checks are checks |
| the seven `*Schema.verify` classes | 80 to 200 lines each, the same steps | `SchemaCheck` with the module's codes, labels and grants; public constants (`VERSION`, `TABLES`, …) kept |

Each move is the owner's change, with its own tests, after `platform-jobs` is released. Until then nothing changes in
those modules. Two of the rows are real gaps today (callbacks and notifications keep sending after a restore is
detected); I suggest those two go first.

## 9. Questions for the design chat

1. **Advisory lock or lease row** (section 2): lease row, for the shared `next_due`.
2. **Plain Java or Spring's scheduler** (section 3): plain Java `JobRunner`, wired by `platform-jobs-spring`.
3. **How a job reports** (section 5): one check per job, never required, never readiness; a gate skip is WORKING.
4. **Where `SchemaCheck` lives** (section 6): `platform-jobs` now, or `platform-database` with C.
5. **The gate's entity-keys condition** (section 4): an app-supplied `EntityCondition` until crypto has a public
   "has key" call; or wait for A and build it in.
6. **Order of the later moves** (section 8): integration callbacks and notifications first, as they are the gaps.
