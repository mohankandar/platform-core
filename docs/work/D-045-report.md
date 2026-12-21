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
