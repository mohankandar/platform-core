# PC-E-D046-VERIFY: independent check of the D-046 fix, and isolation tests in the app

Session E, 20 December 2026. Only made-up customers, entities, groups and documents were used. Everything ran in my own
throwaway containers and processes; no protected container and no owner install was touched. I did not read the fix's own
tests (C's) or B's tenant-isolation review.

## 1. Status

| Part | State |
|---|---|
| Independent platform test `CrossCustomerIsolationTest` (15 cases) | **Verdict: passed.** 15 of 15 green on the final 1.4.1 candidate `ceb1685` (and before on `9c3c742`); 10 of 15 red on the 1.4.0 code (section 3) |
| Full release validation of `ceb1685` | **Passed**: 2,154 tests, 0 failures, 0 errors (section 8) |
| Publication checklist on `ceb1685` | **STOP**, the same verdict as A: the release workflow would refuse the tag, and the code is not the reason (section 8) |
| 1.4.0 withdrawal on GitHub | Checked: correct on every point (section 4) |
| Isolation in the app (two entities of one customer) | No crossing found in 3,000+ attempts (section 5) |
| Two customers on one login key, in the app on 1.3.0 | **Crossing reproduced** (section 6): D-046 is in 1.3.0 too |
| Check of the published 1.4.1 artifacts | After 1.4.1 is published (owner 22:07 step 3) |

## 2. The platform test

`platform-identity-jdbc/src/test/java/com/documentplatform/identity/jdbc/CrossCustomerIsolationTest.java`, on branch
`p1/E-d046-verify` (local). PostgreSQL runs in a throwaway container. Two made-up customers, Alpha and Beta, each have one
ACTIVE entity and a group named "reviewers". Beta has an entity group "ops-staff"; Alpha has a platform grant "ops-staff" →
PLATFORM_OPS. Both use one hub key (provider, issuer, audience).

| # | Case | What must hold |
|---|---|---|
| 1 | A person behind a key two customers share | admitted to neither customer's entity; candidates and grants never span two customers |
| 2 | Platform role through a shared key, only one customer holding platform grants | Beta's "ops-staff" never carries Alpha's PLATFORM_OPS |
| 3 | A customer group named like the staff group | no platform role; control: Alpha alone keeps its role |
| 4 | Activating a second customer's connection on a key another customer has ACTIVE | refused through `LoginConnections` and through `store.activate` |
| 5 | Rolling back onto such a key | refused |
| 6 | Setup path (`store.insert` ACTIVE) | refused |
| 7 | Race: Beta's connection switched ACTIVE / DISABLED in a loop for 8 s while people sign in | no answer ever holds Beta's entity |
| 8 | A store that cannot be read (wrong address; a login without SELECT) | admission and platform roles refused |
| 9 | Unknown key, no groups, a group name differing in case or spaces, another audience | nothing admitted; control: Alpha reaches Alpha |
| 10 | Creating Beta's connection as DRAFT / VALIDATED / ACTIVE on Alpha's key | never ACTIVE; Alpha's people still reach Alpha's entity only |
| 11 | `store.update` / `updateTested` moving Beta's ACTIVE connection onto Alpha's key; a VALIDATED one straight to ACTIVE | refused |
| 12 | Issuer variants of Alpha's key: trailing slash, host in capitals, scheme in capitals, `:443` | Beta may not be ACTIVE on any of them (path case is left out on purpose: per RFC 3986 it is another issuer) |
| 13 | Tenant mapping: Beta's grants and platform grant on the hub issuer without a Beta connection; a connection for a customer that does not exist; an entity moved to Beta | Alpha's people get nothing of Beta's; the unknown customer's connection is not stored; the moved entity is no longer reached |
| 15 | The database itself (identity V7), written by direct SQL as the schema owner: a second customer ACTIVE on the key, inserted or updated, in each issuer spelling | refused when written |
| 14 | One customer only: groups named like the staff group (`OPS-STAFF`, `ops-staff `, `ops-staff-users`); an entity grant claiming PLATFORM_OPS | no platform role, and the entity grant does not bring it into the entity; control: the platform grant does |

At identity V7 the database refuses the old state itself, so the cases that check a reader against older data (1, 2, 7) drop the one-key index first, and only after the store was tried. The race case also asserts that Beta's connection really was switched (more than 50 times).

How it is run on a commit: copy the file onto that commit (detached), then
`mvn -pl platform-identity-jdbc -am verify -Dtest=CrossCustomerIsolationTest -Dsurefire.failIfNoSpecifiedTests=false`.

## 3. Results on each commit

| Commit | What it is | Result |
|---|---|---|
| `6f0f0d6` | release/1.4.0 = the code of the tag `ebe007c` | cases 1–9: 5 of 8 red at first run; **all 14: 9 red, 5 green** (red: 1, 2, 4, 5, 6, 7, 10, 11, 12) |
| `2ce29f3` | C's fix, part 1 (reading side) | 5 of 8 green; the three store writes (4, 5, 6) red |
| `0bbe9a7` | PR #141, first head | 5 of 8 green; 4–6 red; **race (7) red**: answers holding both customers' entities (32 admitted, 113 refused in 8 s) |
| `868186b` | PR #141 on `release/1.4.1`, interim | not run: C asked me to wait for the final head |
| `6f0f0d6` | the 1.4.0 code again, with case 15 added | **10 of 15 red** (the 9 above plus 15) |
| `9c3c742` | C's head on `release/1.4.1` before `ceb1685` (identity V7, store guards, lookup guard in each statement) | **15 of 15 green** (18.7 s); the race and the shared-key read cases green in 3 more runs |
| `0ef0d5c` | `9c3c742` plus release notes only (`git diff` outside `docs/`: none) | the same code, so the same result |
| **`ceb1685`** | **PR #141's final head**: one issuer rule, the SQL function `idn_issuer_key(text)` used by the generated column, the store guard and the lookup (V7 changed in place, not yet released) | **15 of 15 green** (18.1 s); the four sharpest cases (race, shared-key admission, platform role, direct SQL) green in 2 more runs |

Cases 13 and 14 already pass on 1.4.0; they stay in as guards.

Commits of the test: `4fdd645`, `0b3578d`, `689d053`, `1152192` on `p1/E-d046-verify`.

## 4. 1.4.0 withdrawal (owner 22:07, step 1)

I took a baseline at 22:12, before A's change: tag, release, and all 48 Maven packages' 1.4.0 version ID and update time.
At 22:28 I checked again:

- The title is "platform-core 1.4.0 — WITHDRAWN (critical tenant-isolation defect)". The notes open with "WITHDRAWN: do
  not use", give the defect in one sentence, and say "No product may adopt it. Stay on 1.3.0." 1.4.1 is not named.
- `releases/latest` is `platform-core-v1.3.0`. 1.4.0 is neither a draft nor a pre-release.
- The tag `platform-core-v1.4.0` → tag object `05201fe` → `ebe007c`, the same as the baseline.
- All 48 packages are unchanged (same version ID and update time). There are no release assets.
- A Maven package version on GitHub Packages has no deprecated field, so nothing could be marked there.
- `docs/releases/platform-core-v1.4.0.md` on next still has the original text (the design chat decides).

Section 6 shows that "Stay on 1.3.0" does not avoid D-046.

## 5. Isolation in the app

### Set-up

- **App build:** the app's `next` (`70f5dda3`, platform 1.3.0 from Packages), built in my own worktree.
- **Throwaway services:** PostgreSQL `e-d046-pg` (127.0.0.1:55471) and a dev-mode Vault `e-d046-vault` (127.0.0.1:55473,
  Transit only, a random root token in a scratch file).
- **Sign-in:** platform-core's `MockIssuer` on 127.0.0.1, plus a small mint endpoint for signed test tokens.
- **Start-up:** schema step, setup command (licence, customer, two slots, login connection, role mapping), demo step,
  then the app in OIDC mode on 127.0.0.1:55474. Pages are read by the app itself (its standard reading setting).
- **Two entities of one customer:** ENT-DEMO-0001 ("Alpha") and ENT-DEMO-0002 ("Beta"). Each has its own groups for
  every entity role: processor, Business Admin, supervisor, IT admin, reviewer, report viewer and approver.
- **Data:** each entity has one made-up case: case fields with a distinct contract and member number, and one one-page
  PDF with a marker word. Alpha's case went through to export; Beta's waits for review.

### Attempts and results

The sweep reads every route from the app's controllers (231 routes). For each route it fills each path variable with the
other entity's real IDs: case, document, artifact, finding and job IDs, the slot and the entity ID. It calls the route as
a person holding every role of their own entity, in both directions. An answer counts as a crossing when it holds any of
the other entity's IDs or field values. In the positive control, each person reads their own data; the same detector
finds that data in 36 to 72 answers, so it works.

| # | Attempt | Calls | Result |
|---|---|---|---|
| A1 | Every GET route with the other entity's IDs: plain; with `X-Selected-Tenant-Id` = the other entity; with spoofed `X-Tenant-Id` / `X-Actor-Id` / `X-Actor-Roles` / `X-Integration-Client` | 582 (97 routes), run 4 times, also after findings existed | **0 crossings** (230 × 200 of the caller's own data, 228 × 403, 104 × 404, 20 × 400) |
| A2 | Every write route (POST / PUT / DELETE / PATCH) with the other entity's IDs in the path | 528 (85 routes), run twice | **0 accepted**; a checksum of every row of every entity table, before and after: no row of the other entity changed (only the callers' own sign-in times) |
| A3 | Search: dashboard search by the other entity's full and partial contract number, member number, marker word and case ID | 10 | 0 hits; control: a person's own case is found by the full and the partial number |
| A4 | Audit list, CSV export by the other entity's case, person and request IDs | 8 | 0 hits; control: a person's own audit records are found, and the 110 KB CSV holds none of the other entity's |
| A5 | Own case ID mixed with the other entity's document ID (field marks, field page, fallback preview), and the reverse | 8 | refused or empty; the same empty answer as for an unknown ID, so no oracle |
| A6 | Downloads: the other entity's redacted content by its document ID and by its artifact ID | 4 | 403 |
| A7 | ID tricks: other case ID in capitals, with spaces | 4 | 404 / 400 |
| A8 | Upload into, and submit, the other entity's case | 4 | 404 |
| A9 | Cached data and reused threads: both entities' people calling the same seven endpoints at the same time, 60 rounds | 840 | 0 crossings; `/me` always names the caller |
| A10 | Background jobs: every job, document, lease, storage pin and report row has the same entity as its case | all rows | 0 mismatches |
| A11 | Stored and exported files | all files | each file lies only under its own entity's folder; Alpha's export holds none of Beta's values |
| A12 | Platform staff (`Ops-Staff`): support incident search by the other entity's ID, case, document or business identifier | 4 | 403 (staff of the same customer; would not be a crossing anyway) |
| A13 | An Alpha Business Admin activating Beta's slot | 1 | refused: an admin manages only the slots their own groups administer |

The attempt scripts and their raw results (status, code and size per call; never document text) are in my session
scratch folder: `sweep.mjs`, `probes.mjs`, `concurrent.mjs`, `collect.mjs`, `snap.sh` and `sweep-*.json`.

### Found on the way (not crossings)

- A successful slot activation answers `{"done":true,"code":"ACTIVATED","message":"The entity could not be changed. The
  screen says why."}`: the message contradicts the result.
- `POST /api/v1/findings/{findingId}/confirm`, `/dismiss` and `/bounding-box` answer 500 (`LV-SYS-001`) for any unknown
  finding ID, not 404. The answer is the same for every unknown ID, so it reveals nothing.
- `GET /api/v1/packages/{packageId}/case-field-check/page` answers 409 `LV-SYS-001` when the document is not in the case.

## 6. Two customers on one login key, in the app (platform 1.3.0)

The app's setup allows one customer per database. To get the state of a hosted installation with two customers, I wrote
a second made-up customer `TEN-OTHER-9001` straight into my throwaway database: an ACTIVE entity, its row in the app's
own `tenants` table, an ACTIVE login connection on the same key as TEN-DEMO-0001, and a grant for the same-named group
`Alpha-Users`.

| Attempt | Result |
|---|---|
| Without the app's own `tenants` row | refused: the app counts an entity only with an ACTIVE row of its own |
| With it, after the 30 s cache: a TEN-DEMO-0001 person in `Alpha-Users` | **crossed**: `/api/v1/me/tenants` lists the other customer's entity, and `GET /api/v1/packages` with it selected answers 200 |
| TEN-DEMO-0001's `Ops-Staff` person | **crossed**: PLATFORM_OPERATIONS_ADMIN on the other customer's entity |

**What this means:**

- D-046 is in 1.3.0 as well, so "Stay on 1.3.0" does not avoid it. It is posted as URGENT (22:35).
- **Exposure today:** two customers must be in one database on one key. A single-customer installation is not exposed
  unless someone writes the database directly.
- **The fix:** the 1.4.1 fix closes it at the platform. My platform cases 1, 2 and 7 are the same state.

After the test I removed the second customer's rows. The database has one customer again.

## 7. Clean-up

Things still running, mine only: the containers `e-d046-pg` and `e-d046-vault`, the app on 127.0.0.1:55474 and the mock
issuer. I keep them for the 1.4.1 check of the published artifacts. Afterwards I remove them with `docker rm -f -v` and stop
the processes.

## 8. Release validation and publication checklist on `ceb1685`

**Full validation.** `mvn -B clean verify` of the whole reactor on `ceb16852489301e5fba78a34099ec83a55057281` on this
laptop: BUILD SUCCESS in 11:06 min, 2,154 tests, 0 failures, 0 errors, 21 skipped. The skips happen on this laptop only:
- 18 need TLS to 127.0.0.1, which the laptop's antivirus intercepts: identity-spring 2, integration-testkit 8,
  notifications-spring 6, syslog-testkit 2.
- 3 need symbolic links, which this Windows account can't make: integration-sftp 2, `WatchedFolder` 1.

CI run 50729426677 on the same commit ran all 2,154 with 0 skipped. platform-setup runs 56 tests. The 57th `@Test` is in
`DemoFilesGenerator`, which is not a default test class.

**Publication checklist: STOP**, the same verdict as A, checked myself.
- At `ceb1685`, 50 of the 53 POMs still say `1.4.0`. The other 3 are `examples/sample-app`, outside the reactor and
  pinned to 1.2.0 as in 1.3.0.
- `release/1.4.1` is `ebe007c` (the 1.4.0 tag's commit), and #141 is open.
- `release.yml` takes a patch tag only from `release/<major>.<minor>.x` (here `release/1.4.x`, which does not exist), and
  only with a successful `ci.yml` **push** run for that exact SHA. `ci.yml` pushes run only on main and `release/n.n.x`,
  and `ceb1685` has a pull-request run only.

The way out needs the owner's yes:
1. `release/1.4.x` at `ebe007c`.
2. #141 merged there.
3. A version-only change to 1.4.1.

For my GO on the resulting commit I check:
- `git diff ceb1685 <final>` is exactly the 50 version lines;
- push CI on `<final>` is green with 0 skipped;
- my 15 cases pass again on `<final>`.

Tag only after that push CI is green: a tag pushed earlier fails the guard, and a tag is never moved or reused.

## 9. The final 1.4.1 commit `3479567`

The owner approved the release route. A created `release/1.4.x` at `ab2f500` (the #141 merge on `ebe007c`, with the same
tree as `ceb1685`). #147 then changed the version only, and its merge is `3479567c7a6c8c0f3d5aabd620bf4494801343df`.

| Check | Result |
|---|---|
| `git diff ceb1685 3479567` | 50 files, all reactor `pom.xml`, exactly 50 × `1.4.0` → `1.4.1`; `examples/` untouched |
| Full `mvn -B clean verify` | BUILD SUCCESS, 11:17 min, all 50 projects at 1.4.1. 2,154 tests, 0 failures, 0 errors. 21 skipped: the same laptop-only 21 as on `ceb1685` |
| The 15 cases | 15 of 15 green, 0 skipped (19.1 s) |
| Push CI, run 50738731115 (`release/1.4.x`) | success. Class lines add up to 2,154, none skipped. The 9 classes holding the 21 laptop skips ran with their full totals in CI, with 0 failures, errors or skips |

The full build ran in a separate worktree. The first try, in the worktree the editor has open, stopped after 50 s: the
editor rebuilt `target/classes` under it after a branch switch.

**Group names (D-053, owner's condition of 00:32).** Grants match the groups claim's exact string. There is no group ID.
- **Cross-customer access: not possible.** Grants are read only under the token's own customer's connection, and a key
  that two customers share is refused.
- **Staff escalation and unintended roles: possible within one customer,** for anyone in that customer's login system
  who can create, rename or reuse a group name.
- An installation that maps permanent group IDs is not affected, since matching is exact on any string.

By the owner's rule this is a STOP. 1.4.1 waits for the owner's decision, and the technical evidence above is complete
for `3479567`.
