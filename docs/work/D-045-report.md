# D-045: the senders onto platform-jobs (report)

Defect D-045: the integration callbacks and the notifications kept sending after a restored database was detected
(design `docs/design/jobs.md`, section 8). One PR per sender.

## Part 1: the integration callback sender

**What changed**: `platform-integration-spring`.

- **With platform-jobs-spring in the app**, the new `IntegrationJobsAutoConfiguration` gives three `Job` beans in
  place of the `IntegrationWorker`. Platform-jobs-spring's job runner decides: with `platform.jobs.enabled=false`
  there is none, and the `IntegrationWorker` runs as before (an earlier draft left such an app with neither, so no
  callback would ever have been sent). The jobs, as in design section 8:

  | Job | Scope | Every | Gated by |
  |---|---|---|---|
  | `integration.callbacks` | every instance (the outbox's row claims share the work) | `worker.every` | `erase-log`, `licence` |
  | `integration.credentials` | one instance | `worker.every` | none |
  | `integration.purge` | one instance | 1 day | none |

  The callbacks job does what the worker did: batches of 50, at most 20 a run. Between batches it checks the gate
  again and `stillHeld()`.
- **Without platform-jobs-spring**, the `IntegrationWorker` runs exactly as before (`@ConditionalOnMissingClass`).
- `worker.enabled=false` still makes neither, and `platform.jobs.jobs[<name>].*` applies to each job.
- A failing run is now the job runner's `JOB_FAILED` with the exception's code. As before, the exception's text is
  never logged.

**What is the same**: what is sent, the signature, the retry back-off and window, the row claims, the certificate
switches, and the purge's keep time. **What changes is only when**: while the `erase-log` or `licence` condition is
closed, no callback is attempted. Waiting entries keep their due time and go out when the gate opens. One that
waited past its give-up window is given up at its next attempt, as any late entry is.

**Needs the jobs table**: the two one-instance jobs need `job_lease`. An app that adds platform-jobs-spring runs the
jobs schema step (`docs/install/jobs.md` section 1). app-check's all-together app now migrates `db/platform/jobs`
too; before this change no module had a one-instance job there.

**After E's look**: the guide says that a callback whose window ended during a pause is given up (it can be
resent), and that `platform.jobs.jobs[integration.callbacks].enabled=false` leaves nothing sending them. The
`worker.every` check is now one helper. With 1.4.0 released, the guide's mark and the release line name 1.5.0
(`docs/releases/platform-core-v1.5.0.md`).

**Tests**: `IntegrationJobsTest` (6), with the real job runner, `InMemoryJobLeases`, the in-memory outbox and
one-second runs:
- the jobs instead of the worker, with their names, scopes, gates and intervals, and a waiting callback attempted;
- a closed `erase-log` condition (a `ManualGate`): nothing attempted in 3 s, then attempted once it opens;
- a closed condition the callbacks are not gated by leaves them running;
- without platform-jobs-spring the worker, and no jobs;
- with `platform.jobs.enabled=false` the worker, no jobs, and a waiting callback attempted;
- `worker.enabled=false`: neither.

`IntegrationWiringTest` keeps the worker's own wiring by filtering platform-jobs-spring out of its class loader.
Local: integration-spring 15, app-check 27, catalogue 13, all green.

**Docs**: `docs/install/integration.md` section 1 (the jobs table), the design's section 8 row marked built, the
CLAUDE.md row, the 1.5.0 release notes, the API record.

## Part 2: the notifications tick and sender

**What changed**: `platform-notifications-spring`.

- **With platform-jobs-spring in the app and its job runner running**, the new `NotificationJobsAutoConfiguration`
  makes the `NotificationWorkers` before the module's own configuration does, so the latter backs off:
  - the tick is the job `notifications.tick` instead of its own thread;
  - the sender stays its own thread, woken by each publish, and asks the work gate before each batch.
- **Without platform-jobs-spring, or with `platform.jobs.enabled=false`** (no job runner), the workers run exactly as
  before: the tick thread, and the sender ungated. The existing tests, which list only
  `NotificationsAutoConfiguration`, keep that path.

| Job | Scope | Every | Gated by |
|---|---|---|---|
| `notifications.tick` | every instance | `tick-interval` (1 s to 5 min, default 1 min) | `erase-log` |

The sender is held by the same condition.

**Gated by `erase-log` only, not `licence`.** The licence notices ("grace ending", "grace over", "intake stopped")
are condition alerts that the tick queues and the sender sends. Gating by `licence` would stop the very messages that
tell people the licence ended. The jobs design keeps `licensing.notices` ungated by `licence` for the same reason. The
design chat confirmed: `erase-log` only, and the every-instance timing as built.

**Two deviations from the design table (section 8), so that nothing changes in when things run:**

- **The tick runs on every instance, not one instance.** A one-instance job is tried at most once a minute, and the
  tick interval may be as short as 1 s. The tick already ran on every instance, and the outbox's claims and the
  condition rows make that safe, so this keeps it as it was. Moving it to one instance would change when alerts and
  summaries are queued, so I did not do that here.
- **The approvals' housekeeping stays inside the tick, not in a daily job of its own.** The order is kept: requests
  expired longer than `retention` ago are purged before the expired ones are told. That way a request is never
  announced a month late after an outage. A separate job would lose that order.

**What is the same**: what is queued and sent, the retries, the claims, the approvals' purge and notices, and the
failure logging of the sender. **What changes is only when**:

- While `erase-log` is closed (a restored database before its replay), the tick is skipped and the sender sends no
  batch. Waiting messages keep their due times and go out once it opens.
- A tick that fails is now the job runner's `JOB_FAILED` with the exception's code, never its text. Both parts are
  still tried; the first failure is thrown after the second has run.
- The first tick now comes after `min(tick-interval, 1 min)` plus up to 10 %, the job runner's rule; before, it came
  after one `tick-interval`.

**How the gate reaches the sender**: the work gate is built from every job bean, the tick among them, so the
workers look the gate up at the sender's first batch, not when they are made. A gate that cannot answer counts as
closed.

**After E's look**: the guide says that `platform.jobs.jobs[notifications.tick].every` wins over `tick-interval` when
set, and that waiting messages go out within the gate cache plus the poll interval once the gate opens. A gate that
cannot be asked is now logged once at WARNING (exception class only) and still holds the sending back.

**Tests**: `NotificationJobsTest` (5), with the real job runner and a silent mail server on 127.0.0.1 (each
connection is a send begun; the test reads no message):

- the tick job's name, scope, gate and interval, no tick thread, and a condition alert queued by the job and then
  sent;
- a closed `erase-log` condition (a `ManualGate`): nothing sent in 4 s, neither a publish nor an alert; sent once it
  opens;
- a closed `licence` condition leaves the sending going;
- `platform.jobs.enabled=false`: the tick thread, no job;
- without platform-jobs-spring (filtered class loader): the tick thread, no job.

The rest of notifications-spring and integration-spring stay green, and so do app check and the catalogue.

**Docs**: install guide notifications section 6, the jobs design's section 8 row, the CLAUDE.md row and the API
record. The release line is in `docs/releases/platform-core-v1.5.0.md`.
