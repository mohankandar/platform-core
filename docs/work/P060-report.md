# P060 report · two security fixes, carried in 1.4.0 instead of a 1.3.1 patch

**Changed plan.** On 2026-12-20 the design chat decided that both parts go into the 1.4.0 round, which reaches main through
`next`. So this task made no `release/1.3.x` branch, no `fix/1.3.1` branch, no 1.3.1 tag and no install proof. The
1.4.0 release note (`docs/releases/platform-core-v1.4.0.md`) lists both changes as behaviour changes. The BOM check is
for that release.

Pull request #109 into `next`. It was merged at `7aed049` with `--match-head-commit`, merge commit `d971b63`, after
C's look (passed, no musts or shoulds). Its `verify` run 50672716899 was green. That run's first try failed before any
test: Maven Central answered 429.

## Part A · no silent "recipient = approver" (`platform-notifications-spring`)

- Test first: `a791b48`. `ApprovalWiringTest` ran 9 tests, 2 failed on the old code.
- Code: `4763804`. Approval types without an `ApproverCheck` bean now stop the app with `NOTIF_APPROVER_CHECK_MISSING`.
  The setting `platform.notifications.approvals.recipients-are-approvers=true` accepts checking against the recipient
  list. With that setting, start-up logs one warning that names the risk. Several checks with none marked primary are
  still refused, even with the setting on.
- Test fix: `7aed049`. The first PR run failed the warning test. The warning was logged, but Java logging's console
  handler keeps the error stream it found first, so whether the captured console saw it depended on which test ran
  before. The test now reads the wiring's own log records. All 57 tests of the module pass together.

## Part B · the support bundle keeps the app's own settings only (`platform-monitoring`, `-spring`, `platform-errors`)

- Test first: `ccd75df`.
  - `LeakBackstopTest.vaultLoginIdsAreRemoved` failed on the old `SafeText`.
  - The new `BundleImportsTest` does not compile against the old code. So the old rule was put back for one run on the
    new code: 5 of its 6 tests failed. Then the file was restored.
- Code: `d05c65b`.
  - Spring's own config sources are kept only from Spring's default places and only for `application*` files. The
    command line and `spring.application.json` are kept too.
  - Imported files stay out unless the app names them in `platform.monitoring.support-bundle.include-imports`. The
    names of the sources left out go into `configuration-left-out.txt`, scrubbed.
  - `SafeText` removes Vault role IDs and secret IDs.
- Records: `d973ec9`, the error catalogue (688 codes), `code-names.txt` and `public-api-1.txt`.

## Docs

`4feb2c3`: the install and design guides for notifications and monitoring, the switch-over guide ("New in 1.4.0"), and
the 1.4.0 release note. All of them now say that SMTP through the proxy comes in 1.5.0.

## Later, not done here

- C's note: `include-imports` matches by file name only. Naming `application.yml` there admits every imported file
  with that name. A form that also names the location can follow if someone needs it.
- For apps that start with `--spring.config.additional-location`: their extra settings file leaves the support bundle
  until they name it in `include-imports`. The release note says so.

No other product's name or behaviour in code.
