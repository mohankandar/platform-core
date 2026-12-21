# Background jobs: install guide

`platform-jobs` runs an app's background jobs: purges, review notices, chain checks, retries. Design:
`docs/design/jobs.md`.

- **One instance at a time.** A job that must run on one app instance at a time ("one-instance") holds a row in the
  table `job_lease` while it runs. The row also records when the job is next due, so a daily job runs once a day for
  the whole installation, however many instances there are.
- **The work gate.** A job takes no new work while the app may not, for example after a database restore, before the
  erase replay has run, or once the licence's grace period has ended.

Nothing is stored but job names, instance IDs, times, outcomes and code names.

## 1. Database

Needed only when the app has a one-instance job. The app's log names the jobs at start-up when the table is
missing.

1. Run the jobs schema step as the schema owner. It is a separate Flyway run:
   - location `classpath:db/platform/jobs`;
   - history table `job_schema_history`.

   The app never creates the table itself. At start-up it checks `job_schema_version`, and refuses to start with a
   `JOB_TABLES_*`, `JOB_VERSION_*` or `JOB_PRIVILEGES_MISSING` code until the table is right.
2. Grant the app's database user only these rights. No DELETE: a job's row stays when the job is removed.

   ```sql
   grant select, insert, update on job_lease to <app user>;
   grant select on job_schema_version to <app user>;
   ```

All times in `job_lease` are the database's own, so the instances' clocks need not agree.

## 2. Settings (`platform.jobs.*`)

| Setting | Default | What |
|---|---|---|
| `enabled` | `true` | `false` runs no job on this instance (an instance kept for requests only). |
| `instance-id` | the host name and process ID | This instance's name in `job_lease` (1 to 128 letters, digits, `.` `:` `_` `-`). Never a secret. |
| `lease` | `5m` | How long a claim holds before another instance may take a job over (1 second to 1 hour). It is renewed every third of it while the job runs. |
| `stop-grace` | `10s` | How long a running job may finish when the app stops (0 to 10 minutes); after that it is interrupted and stays due for another instance. |
| `gate-cache` | `30s` | How long the work gate keeps each answer (0 to 10 minutes). |
| `jobs[<name>].enabled` | `true` | `false` switches one job off on this instance. Use brackets, as job names have dots: `platform.jobs.jobs[modelgov.purge].enabled=false`. |
| `jobs[<name>].every` | the job's own | Another interval for one job (1 second to 7 days). |

A wrong setting stops the start with `JOB_SETTINGS_INVALID`, listing every problem by its setting's name. A job's
name that the app does not have is a problem too.

## 3. The work gate

The gate holds back new work only. Viewing and export are never held back, and some jobs are never gated: purges,
checks, and the erase guard's own recheck. Its conditions come from the modules the app has:

| Condition | Closed when | Code in the log |
|---|---|---|
| `erase-log` | a database restore is detected and the erase replay has not run, or the erase log cannot be reached | the erase guard's own, such as `ERASE_LOG_RESTORE_DETECTED` |
| `licence` | the licence has not started, or its grace period has ended | the state, `NOT_STARTED` or `EXPIRED_GRACE_OVER` |
| the app's own | the app says so | the app's |

A change is logged once each way:
- `JOB_GATE_CLOSED`, with the condition and its code;
- `JOB_GATE_OPEN`.

A job paused by the gate is not a failure, and it runs as soon as the gate opens.

## 4. Health and meters

**One check per job, `job:<name>` (group `jobs`).** It is never required at start-up and never part of readiness.

| State | When |
|---|---|
| WORKING | the last run finished, or it was paused by the gate |
| HAVING_PROBLEMS, `JOB_FAILED` | the last run failed; its own code is in the details as `lastCode` |
| HAVING_PROBLEMS, `JOB_LEASE_LOST` | the run lost its lease while it ran |
| HAVING_PROBLEMS, `JOB_OVERDUE` | no run finished within three intervals after it was due |
| DOWN, `JOB_STORE_FAILED` | `job_lease` cannot be read |

**Meters (with Micrometer):**
- `platform.job.runs{job, outcome}`, where the outcome is `OK`, `FAILED`, `LEASE_LOST`, `SKIPPED_GATE` or `STORE_FAILED` (the run's outcome could not be recorded; the job runs again once its lease runs out);
- `platform.job.duration{job}`.

## 5. Codes

| Code | What to do |
|---|---|
| `JOB_FAILED` | Follow the job's own code (`lastCode` in its check, and in the log line with the reference). The job runs again at its next interval. |
| `JOB_LEASE_LOST` | Check the database was reachable from that instance. If runs often take longer than the lease, raise `platform.jobs.lease`. |
| `JOB_OVERDUE` | Check that at least one instance runs with `platform.jobs.enabled=true`, and look at the job's last code. |
| `JOB_STORE_FAILED` | Check the database is reachable and the app's user has the rights of section 1. |
| `JOB_GATE_CLOSED` / `JOB_GATE_OPEN` | Follow the condition's own code; work starts again by itself. |
| `JOB_NAME_INVALID` | A fault in the app's build: report it to the app's makers. |
| `JOB_SETTINGS_INVALID` | Correct each setting the message lists (section 2). |
| `JOB_TABLES_MISSING`, `JOB_VERSION_*`, `JOB_TABLES_INCOMPLETE`, `JOB_PRIVILEGES_MISSING`, `JOB_CHECK_FAILED` | Run the schema step or grant the rights (section 1), as the message says. |
