# D-045: integration callbacks and notifications on platform-jobs

Part 1 (the integration callback sender) is PR #138; this file gets its Part 1 section from there when both are in
`next`.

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
tell people the licence ended. The jobs design keeps `licensing.notices` ungated by `licence` for the same reason. I
asked the design chat and built it this way meanwhile; adding `licence` is one constant (`GATE`).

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
record. The release-notes entry waits for the next release's file (1.4.0 is being released).
