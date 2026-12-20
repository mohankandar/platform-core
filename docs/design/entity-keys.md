# A wrapping key per entity (1.4.0)

**Status: decided 2026-12-20 (all five questions of section 11 as recommended). Step 1 of section 10 is built.** Extends `docs/design/crypto.md`. Decided before this note: the wrapping key becomes
per entity, the **fingerprint key stays per customer** (so stored search fingerprints stay valid).

## 1. Why

Today one wrapping key protects everything of a customer. With a key per entity:

- one entity's stored data does not open with another entity's key, also when rows are mixed up in the database;
- one entity's key can be rotated, and later destroyed, without touching the others.

What it does not do: the app's own login may use every entity's key, so it is no protection against a taken-over app server.

## 2. How stored data names its key

A wrapped data key is a text that the app stores (`vault:v3:…`). It does not say which key wrapped it. New data under an
entity's key gets the entity in front:

```
vault:v3:…                      the customer's key, as today
en1.<32 hex entity>.vault:v3:…  the entity's key
```

- **No stored byte changes.** The wrapped key is not part of the authenticated data in any of the three formats (values,
  record envelopes, streams), so old data stays as it is, and moving it changes only the wrapped key.
- **No schema change.** Checked: `fld_record.envelope` and `int_credential.sealed` are `text`, and their checks look only at
  the outer prefix, which stays.
- **A wrong entity is refused before any key is used:** new code `CRYPTO_WRONG_ENTITY`. A key service without keys per
  entity refuses an entity's scope with `CRYPTO_ENTITY_KEYS_UNSUPPORTED`. Removing the prefix by hand does not
  help: the customer's key cannot open what the entity's key wrapped.
- **1.3.0 cannot read it.** After the first data under an entity key, going back to 1.3.0 is no longer possible. So it is
  switched on separately from the upgrade (section 5).

## 3. The interface

- `KeyScope`: a customer, or a customer and one entity (UUID).
- `KeyService` gets its wrapping-key methods with a `KeyScope`, as default methods. For a customer they call today's method. For
  an entity, a key service that has no entity keys **fails**; it never falls back to the customer's key silently.
  A key service brings its keys per entity through `KeyService.EntityKeys` (`entityKeys()`); the `KeyScope` calls add
  and check the entity in front of the wrapped key, so a key service never sees it.
- `ValueCipher`, `RecordCipher` and `StreamCipher` get the same calls with a `KeyScope`. Reading takes the scope the caller
  expects and accepts that entity's key, or the customer's key for data that was not moved yet.
- Every 1.x signature stays and keeps using the customer's key.
- Vault key name: `customer-<customer hex>-e-<entity hex>`. The app's policy names `customer-*`, so it already covers it.

**Who uses it:** case fields (they know the entity) and uploaded client certificates when the app switches entity keys on;
stored files by passing the entity. The erase log uses only the fingerprint key and does not change.

**Cost:** a page of case records needs one key service call while all of it is under one key, and two while old and new data are
mixed. The "one call per page" text in the fields guide has to say so.

## 4. Creating the keys

Only the set-up step may create keys, and it knows the entities from the licence. `setup apply` creates one key per entity slot
and leaves existing ones alone.

**An entity added later** needs `setup apply` again before it can store anything. Until then sealing fails with
`CRYPTO_KEY_MISSING`. So that this never shows up as failed work, an entity cannot be activated while its key is missing, and the
refusal says what IT has to run.

## 5. Switching it on

`platform.crypto.entity-keys.enabled`, default `false`.

1. Upgrade to 1.4.0 and run it for as long as a way back to 1.3.0 is wanted.
2. Run `setup apply`: it creates the entity keys.
3. Set `enabled=true`. The app does not start while an active entity has no key. New data goes under the entity's key.
4. Run `--rewrap-keys` (section 6) to move the old data.

## 6. Moving old data: `--rewrap-keys`

The ciphers' `rewrap` takes the target scope and does one of two things:

| The data is under | What happens | Data key seen by the app |
|---|---|---|
| the same key, an older version | Vault rewraps it, as today | no |
| the customer's key, and the target is the entity's | unwrap with the customer's key, wrap with the entity's | yes, in memory for that moment, then wiped; the same as on every read |

The second case needs one new right in the app's Vault policy: `update` on `transit/encrypt/customer-*`. It gives no new way to
read anything: the same login already gets and opens data keys.

The app keeps its own loop over its rows (guarded update, resumable, counts only); platform-core does one item. **A key version
alone no longer says whether data is old**: version 3 of the customer's key and version 1 of an entity's key are different keys.
An app that selects rows by `key_version < n` must also look at which key.

**Client certificates cannot be moved today:** a trigger in `int_credential` refuses any change of a sealed certificate, and
`IntegrationCredentials` has no rewrap. They stay under the customer's key until they are replaced by a new certificate.

## 7. Old key versions

**In use:** each store answers "which is the oldest version still in use, per key" through one interface, `KeyVersionsInUse`.
platform-core brings it for case fields and certificates; the app adds its own stores.

**Daily check** `key-versions` in monitoring: for each key, the lowest version Vault still opens must not be above the oldest in
use. If it is, stored data no longer opens: the check is DOWN with its own code, and the monitoring event is the alert. It also
warns when a store cannot answer.

**Raising the lowest version** only through `KeyVersionRaise`, which refuses with the store and the count while anything is
older. The app offers it as a command, because only the app knows its stores. It needs its own Vault policy, given to that run
only, that may change `min_decryption_version` and nothing else.

Limits to state in the guide:

- An administrator can still raise it in Vault directly. The daily check finds that; nothing here can prevent it.
- **Database backups still hold the old wrapped keys.** Raise only when every backup from before the move has expired (35 days by
  default). The command asks for the date of the last complete `--rewrap-keys` and refuses inside the backup retention. Raising
  can be undone in Vault, as long as nobody trimmed the old versions.

## 7a. Step 3 in detail (decided 16:37, built)

**`KeyVersionsInUse`** (platform-crypto, plain Java): `List<InUse> oldest()`, one `InUse(store, KeyScope, oldestVersion,
count, unknown)` per key the store holds data under; `unknown` counts items whose version the store cannot tell. A store
that cannot answer throws; the caller names the store.

**Case fields:** the envelope (`pck1.` + base64) does not show its key in SQL, and reading every envelope daily is a full
scan in Java. So schema V4 adds two columns to `fld_record`, `wrap_entity` (null = the customer's key) and `wrap_version`,
written on every write and rewrap in the same statement. Rows from before V4 have `wrap_version` null and count as
`unknown`; `FieldValues.rewrap` fills them. The query is one `group by` over an index. No backfill in the schema step
(it cannot open envelopes).

**Certificates:** `int_credential` holds a few rows per integration; its `KeyVersionsInUse` reads the sealed values
(`pcv1.`) and asks `ValueCipher.keyVersion`, no schema change. That code sits in platform-integration (not in A's list).

**Daily check `key-versions`** (platform-crypto-spring, a `DependencyCheck` bean when platform-monitoring is on the
classpath, as model-governance-spring does; every 24 h, not required at start): for each key in use it reads the key's
`min_decryption_version` (read only, the app's policy) and is DOWN with `CRYPTO_KEY_VERSION_CUT_OFF` when that is above the
oldest version in use (stored data no longer opens), HAVING_PROBLEMS with `CRYPTO_KEY_VERSIONS_UNKNOWN` when a store cannot
answer or holds `unknown` items. The app's own stores are its `KeyVersionsInUse` beans.

**`KeyVersionRaise`** (platform-crypto): `plan(scope, newLowest, lastFullRewrap, backupRetention)` then `apply`. It refuses
with `CRYPTO_KEY_VERSION_IN_USE` (store and count) while anything is older or `unknown`, and with
`CRYPTO_RAISE_INSIDE_BACKUP_RETENTION` until `lastFullRewrap + backupRetention` has passed (retention 30–90 days, default
35, the erase log's range). It never lowers and never goes above the latest version. Its Vault login is its own
(`PLATFORM_CRYPTO_RAISE_VAULT_*`), policy `platform-crypto-raise`:

```
path "transit/keys/customer-*"        { capabilities = ["read"] }
path "transit/keys/customer-*/config" { capabilities = ["update"]
                                        allowed_parameters = { "min_decryption_version" = [] } }
```

To be proven against Vault in the tests first: that this policy cannot set `deletion_allowed`, `exportable` or
`min_encryption_version`, and cannot rotate, trim or delete.

## 8. Customer exit must find the entity keys

`crypto destroy-customer-keys` destroys two keys today. With entity keys it would leave the entities' data readable and still
write the certificate. So it must list the customer's keys in Vault and destroy all of them, and fail if it cannot list them.
That needs `list` on `transit/keys` in the offboard policy. The result file gets one entry per entity key, role `ENTITY_WRAPPING`.

**This ships together with the entity keys, never later.**

Destroying one entity's key when only that entity leaves is the natural next step, but is **not in 1.4.0**: data of that entity
may still sit under the customer's key, and the command would have to prove that none does.

## 9. Tests (written first)

- Known answers: every stored 1.3.0 value, record and stream opens unchanged.
- Entity A's data with entity B's scope: `CRYPTO_WRONG_ENTITY`, no key service call; with the prefix removed or swapped: refused.
- Move: each format, both rows of section 6; the stream's bytes and checksum stay the same; a second run finds nothing.
- A key service without entity keys fails and stores nothing.
- Against a real Vault (throwaway container), with exactly the documented policies: create, use, move, raise, destroy.
- Customer exit with three entities leaves no key; without the `list` right it refuses and destroys nothing.
- Raising is refused with one old item left, and inside the backup retention; the daily check is DOWN after a raise made
  directly in Vault.

**Proven against Vault 1.21.4** (`EntityKeysVaultTest`): neither a data key nor `encrypt` creates a missing key with the
app's policy. Vault refuses `encrypt` on a missing key as a create the login may not do (HTTP 403, not 404), so after a
403 the key service reads the key and answers `CRYPTO_KEY_MISSING` when it is not there.

**Proven against Vault 1.21.4** (`KeyVersionRaiseVaultTest`): the raise policy changes `min_decryption_version` and is refused (403) for `deletion_allowed`, `exportable`, `min_encryption_version`, rotate, trim, delete and data keys; the app's own policy cannot raise.

## 10. Order of the work

1. `KeyScope`, the stored form, ciphers, Vault and in-memory key service, customer exit.
2. `setup apply`, the switch, the activation refusal, fields and certificates.
3. `KeyVersionsInUse`, the daily check, `KeyVersionRaise`.

No new library.

## 11. Questions

1. **The stored form** of section 2 (entity in front of the wrapped key)? Recommendation: yes; the alternative, new format
   versions for all three, changes more and gains nothing.
2. **Off by default**, switched on per installation? Recommendation: yes; otherwise an upgrade without `setup apply` stops the app.
3. **The `encrypt` right** in the app's policy, or a separate login for the move? Recommendation: the app's policy.
4. **Client certificates** stay under the customer's key until replaced? Recommendation: yes for 1.4.0. The raise command names
   them as what is still in the way.
5. **One entity leaving** (destroying its key) after 1.4.0? Recommendation: yes, as its own item.
