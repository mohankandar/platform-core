# PC-E-JOBS report · shared job helpers

Built from the design note `docs/design/jobs.md`, approved by the design chat at 19:23. Questions 1, 2, 3, 5 and 6 were
answered as recommended. On question 4, `SchemaCheck` moved to `platform-database`, built by C in #128; C and E agreed
its shape at 19:25 and 19:32.

Pull request #127 into `next`, on branch `p1/E-jobs-design`. It carries C's #128 merged in until #128 reaches `next`.

## Done

New modules `platform-jobs`, `platform-jobs-testkit` and `platform-jobs-spring`, release 1.6.0. No libraries added.

- **`Job` and `JobRunner`:**
  - each job runs on its own daemon thread;
  - the gate is checked first, and a closed gate is a skip, not a failure;
  - a failure is logged once with its code and reference, never the exception's text, and again when the job works;
  - first run after the shorter of the interval and one minute, plus up to 10 %;
  - `stop()` interrupts a running job after the stop grace; a job that then ends frees its lease, so it stays due
    for another instance; a job that ignores the interrupt keeps its lease, no longer renewed, until it runs out, so
    it never runs on two instances at once (D's look, should 1);
  - an exception or an `Error` from a job is a failure and the job's timer goes on (D's look, should 2);
  - a gate condition a job names that the app does not have is logged once at start; a closed condition's reason is
    logged only when it is a fixed word `[A-Z0-9_]{1,64}`; a run whose outcome the store could not record is told to
    the listeners and meters as `STORE_FAILED` (D's look, notes 1, 3 and 4; note 2 is in the conditions' javadoc).
- **RunOnce, through the lease row `job_lease`:**
  - claim only when the job is due and free; renew every third of the lease on the runner's own thread;
  - finish sets the next due time from the run's start; a skip keeps the job due;
  - a fence grows with every claim, and the job sees it in `JobContext.fence()`. `stillHeld()` turns false once the
    lease is lost;
  - every time is the database's `now()`, and each step is one statement;
  - `PostgresJobLeases` runs with the DML-only user and no DELETE right;
  - SQL in `db/platform/jobs`, history table `job_schema_history`;
  - `JobSchema.verify` runs on C's `SchemaCheck` with the `JOB_*` codes.
- **`WorkGate`:**
  - named app-wide and per-entity conditions, checked in order; each answer is cached (`gate-cache`, default 30 s);
  - a condition that throws counts as closed, with its code;
  - a change is logged once each way (`JOB_GATE_CLOSED` / `JOB_GATE_OPEN`);
  - `only(names)` gives a job only its own conditions.
- **`monitoring.JobChecks`:** one check per job, `job:<name>`. It is never required at start-up and never part of
  readiness.
  - HAVING_PROBLEMS on `JOB_FAILED` (the job's own code in the details), on `JOB_LEASE_LOST`, and on `JOB_OVERDUE`
    (no run finished within three intervals);
  - DOWN on `JOB_STORE_FAILED`;
  - a skip by the gate is WORKING.
- **`platform-jobs-spring`:**
  - `platform.jobs.*`, with every problem listed (`JobsConfigException`);
  - one runner as a SmartLifecycle;
  - the lease store: the app's own, else Postgres after the table check. It is needed only when a job is
    one-instance;
  - the gate from the erase guard (`erase-log`), the licence state (`licence`) and the app's condition beans;
  - one `DependencyCheck` bean per `Job` bean;
  - meters `platform.job.runs{job,outcome}` and `platform.job.duration{job}`;
  - a failure analyzer.
- **Docs and shared files:**
  - install guide `docs/install/jobs.md`;
  - codes `JobCode`, with texts;
  - catalogue and API record regenerated, additions only;
  - CLAUDE.md rows;
  - the root module list, the BOM, the catalogue's settings-refusal and schema-check lists, and the app check
    (`jobs` alone and with all the others).

## Changes from the note (marked "(built)" in it)

- **`Decision` has a `reason`.** The licence has no code for "intake stopped", so the licence condition is closed with
  the state's name and no code.
- **One object may be both kinds of condition** under one name.
- **`JobSchema` does not ask `.dmlOnly()`.** Monitoring's database check already warns about a login that is too
  powerful.
- **The Spring settings refusal is `JobsConfigException`,** the same shape every Spring module's refusal has.

## Proofs

- 64 tests in `platform-jobs-testkit`, written and committed first (1344b04), before the code (3c1671c):
  - `LeasesContract` (11 rules), run against the in-memory store (12 tests) and against Postgres (15 tests,
    including eight instances claiming at once → one holder, and database time);
  - `JobRunnerTest` 13: two instances → one run; a daily job once a day; every-instance jobs; the gate skip; a failure
    with its code and no text in the log; a store that is down; renewal past the lease; a lease taken over; stop
    after the grace frees the lease; every settings problem listed;
  - `WorkGateTest` 9;
  - `JobChecksTest` 8;
  - `JobSchemaTest` 7, on Postgres.
- `JobsWiringTest` 14 in `platform-jobs-spring`, committed first (afd1257). It caught two faults, both fixed: a bean
  that is both kinds of condition counted as a duplicate name, and the gate's cache was missing from one test.
- The build checks are green: `CatalogueTest`, `PublicApiTest`, `NoProductNamesGuardTest`, `StableApiTest`,
  `StableNamesTest`, `DependenciesTest`, `BootNamesTest`, `AppContextTest` (12 modules alone and all together) and
  `FailureReportsTest`.

## Follow-ups (each with its owner)

- **D-045, the two gaps:** the integration callbacks and the notifications keep sending after a restore is detected.
  They move onto `platform-jobs` first, with their owners (design note section 8, question 6).
- **Monitoring:** the diagnostic bundle's list of version tables (`DiagnosticBundles.VERSION_TABLES`) should name
  `job_schema_version`. It belongs to monitoring's owner.
- **The other workers** (erase log, model governance, licensing notices) and **the seven `*Schema.verify` classes**
  move later, with their owners, as section 8 lists.
