# PC-A-S4 report: a wrapping key per entity (1.4.0 item 2)

Queue item: S4 key per entity, with the S5 answers (rewrap to the entity's key, a daily check of the lowest usable
version against the oldest in use, a refused raise). Design: `docs/design/entity-keys.md` (section 10, the steps),
`docs/design/crypto.md` sections 7 and 7a. Each step went into `next` through its own PR, with C's look.

## What was built

**Step 1, PR #112** (merged `075c550`): keys per entity and the set-up.
- `KeyScope` (the customer's key, or one entity's), stored form `en1.<32 hex entity>.<wrapped>`; a wrong entity is
  refused before any key is used (`CRYPTO_WRONG_ENTITY`), a key service without entity keys refuses an entity scope
  (`CRYPTO_ENTITY_KEYS_UNSUPPORTED`).
- `rewrap(KeyScope, …)` moves data onto the entity's key without changing the ciphertext, stream bytes or checksum.
- Vault: keys `customer-<hex>-e-<entity hex>`; customer exit lists and destroys every entity key.
- Set-up: one key per licensed slot, created before the database part, existing ones left alone.
- Case fields: `KeyScopes` (`customerOnly()` / `perEntity()`), `FieldValues.withKeyScopes`, `rewrap(ref)`.

**Step 2, PR #115** (merged `f217731`): the switch.
- `platform.crypto.entity-keys.enabled` (off by default; one-way once data is sealed under entity keys).
- `EntityReadiness`: activating or resuming a slot whose key is missing or unreadable is refused with
  `ENTITY_NOT_READY` and the reason; `ActivationOutcome` gains a `reason`.
- Start-up check: with the switch on, the app does not start while an ACTIVE entity has no key
  (`CRYPTO_ENTITY_KEY_MISSING_AT_START`, reported by `CryptoFailureAnalyzer` with its fix). An outage stops the
  check at the first entity and shows in health; it never stops the start.

**Step 3, this PR**: old key versions.
- `KeyVersionsInUse` (each store reports the oldest version it still uses per key), built in for case fields
  (`FieldValues.keyVersionsInUse()`, fields schema V4: `fld_record.wrap_entity` / `wrap_version`) and uploaded
  certificates (`CredentialKeyVersions`).
- `KeyVersionAudit` and `KeyVersionRaise` (plan / apply of `min_decryption_version`): refused while older data or
  data of unknown version remains, and inside the backup retention after the last full rewrap. Vault policy
  `platform-crypto-raise` (only `min_decryption_version`, proven on Vault).
- The daily `key-versions` check (with platform-monitoring): DOWN when stored data no longer opens.
- Codes `CRYPTO_KEY_VERSION_CUT_OFF`, `_VERSIONS_UNKNOWN`, `_VERSION_IN_USE`, `CRYPTO_RAISE_INSIDE_BACKUP_RETENTION`,
  `CRYPTO_RAISE_REQUEST_INVALID`.

## Tests

Tests first in every step; each step's PR lists its commits and the runs. Real-Vault tests ran in a throwaway
container: entity keys 5, key destruction 7, set-up policy 3, raise 3, policy text in the docs 2. Fields on
PostgreSQL: `FieldKeyVersionsPostgresTest` 3. On this branch after merging `next` (`12aaef6`): catalogue 15, app check 26,
crypto-spring 16, crypto-testkit 48, fields 162, fields-testkit 38, `CredentialKeyVersionsTest` 3.

## Looks

- #112: C's look, passed before the merge.
- #115: C 17:45 (two shoulds: the failure analyzer, and stopping at an outage; three notes), fixed in `0d8ce45`,
  passed 18:28.
- Step 3: asked with this PR.

## Notes for the apps

- Records written before 1.4.0 count as "version not known" until the app's rewrap records them, so the first
  raise waits for a full rewrap.
- Stop 1.3.x instances before fields schema V4 (they refuse version 4).
- No return to 1.3.0 once data is under an entity's key.
