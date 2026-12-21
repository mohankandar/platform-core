# Encryption and keys — install guide for IT

**Needs:** Spring Boot 4.2 and Java 21 in the app (`docs/design/platform-baseline.md`).

The app encrypts sensitive case field values (and, in apps that also encrypt documents, the documents) with keys that stay in your key service,
HashiCorp Vault (Transit engine). Each customer has its own two keys there (and, when entity keys are on, one more
per entity); nothing secret is ever stored in the
app's database, files or logs. This page lists what the app needs (module `platform-crypto-spring`).

## 1. Vault

Set up as `docs/design/crypto.md` section 7 says: Transit at `transit/`, the AppRole method at `approle/`, and two
policies:

- `platform-crypto-app` for the **running app**: make data keys, unwrap, rewrap, fingerprints, read key versions,
  and since 1.4.0 `encrypt` (`update` only, never `create`), which moving old data to an entity's key needs.
  It cannot create, rotate, export or delete keys: `encrypt` with a key that does not exist is refused; it never
  makes a new key.
- `platform-crypto-setup` for the **setup command** only (`docs/install/setup.md`), which creates the customer's keys
  and rotates the wrapping key: `create`, `update` and `read` on a key (`transit/keys/+`, one path segment) and
  `update` on its `rotate`, nothing else. A key's settings (`…/config`), trimming old versions (`…/trim`), importing
  key material and deleting are **not granted**, so **it can never make a key unreadable**: no lowest usable version,
  no export or plaintext backup, no delete (P044).
- `platform-crypto-offboard` for `crypto destroy-customer-keys` at customer exit only (section 5): `read` and `delete`
  on a key, `update` on its `…/config` (to allow deletion), and since 1.4.0 `list` on `transit/keys` (to find the
  customer's entity keys; names only). Without `list` the command refuses and destroys nothing. The offboarding run
  gets a login with **only**
  `platform-crypto-offboard`; no other login ever gets it.
- `platform-crypto-raise` (since 1.4.0) for the app's raise command only (section 4): `read` on a key and `update`
  on its `…/config` limited by `allowed_parameters` to `min_decryption_version`. It cannot rotate, trim, delete,
  encrypt or decrypt, and cannot change any other setting (`deletion_allowed`, `exportable`,
  `min_encryption_version`). The raise run gets a login with **only** this policy.
- The set-up, offboard and raise policies are for the Transit mount that holds the customer keys (keep other keys in other
  mounts). Do not write them with a trailing `*` (`transit/keys/customer-*`): in a Vault policy that also covers every
  path below a key, its `config` and `trim` included.

  ```hcl
  # platform-crypto-app
  path "transit/datakey/plaintext/customer-*" { capabilities = ["update"] }
  path "transit/decrypt/customer-*" { capabilities = ["update"] }
  path "transit/rewrap/customer-*" { capabilities = ["update"] }
  path "transit/encrypt/customer-*" { capabilities = ["update"] }
  path "transit/hmac/customer-*" { capabilities = ["update"] }
  path "transit/keys/customer-*" { capabilities = ["read"] }
  path "secret/data/platform/*" { capabilities = ["read"] }
  # platform-crypto-offboard
  path "transit/keys/+" { capabilities = ["read", "delete"] }
  path "transit/keys/+/config" { capabilities = ["update"] }
  path "transit/keys" { capabilities = ["list"] }
  # platform-crypto-raise
  path "transit/keys/+" { capabilities = ["read"] }
  path "transit/keys/+/config" { capabilities = ["update"] allowed_parameters = { "min_decryption_version" = [] } }
  # platform-crypto-setup
  path "transit/keys/+" { capabilities = ["create", "update", "read"] }
  path "transit/keys/+/rotate" { capabilities = ["update"] }
  ```

  **Upgrading from 0.6 or earlier (P044):** replace both policies with the text above, and give the offboarding run a
  login with `platform-crypto-offboard` only. Before, `update` on `transit/keys/customer-*` also covered a key's
  `config` and `trim`, so a set-up login could have thrown old key versions away for good.

- **The app's own policy is the guard.** The app's `KeyService` bean has a `destroyCustomerKeys` method and its
  Vault client can read KV secrets, so what the running app may do in Vault is decided by its policy alone. The
  running app's login gets `platform-crypto-app` only: it **must not** allow `delete` on `transit/keys/*` (key
  deletion) or `create` / `update` on `secret/data/*` (KV writes). Never give the running app the set-up or the
  offboard policy, and never a wider one.

## 2. App settings (`platform.crypto.*`)

| Property | Default | |
|---|---|---|
| `platform.crypto.enabled` | `true` | `false` switches the module off |
| `platform.crypto.tenant-id` | `platform.licensing.tenant-id` | the customer ID (`TEN-…`); the setup command writes `platform.licensing.tenant-id` into `platform-tenant.properties`, which this falls back to |
| `platform.crypto.vault.address` | — | `https://vault.internal:8200` |
| `platform.crypto.vault.namespace` | none | Vault Enterprise / HCP namespace |
| `platform.crypto.vault.login` | `APPROLE` | `APPROLE` (servers), `TOKEN_FILE` (Vault Agent), `TOKEN` (local runs only) |
| `platform.crypto.vault.role-id`, `.secret-id` or `.secret-id-file` | — | AppRole login (role with `token_policies = platform-crypto-app`) |
| `platform.crypto.vault.token-file` | — | `login=TOKEN_FILE`: read again at each login |
| `platform.crypto.vault.token` | — | `login=TOKEN` |
| `platform.crypto.vault.approle-mount` | `approle` | |
| `platform.crypto.vault.transit-mount` | `transit` | |
| `platform.crypto.vault.key-prefix` | `customer-` | the same as the setup command's `PLATFORM_SETUP_VAULT_KEY_PREFIX` |
| `platform.crypto.vault.timeout` | `10s` | 1s to 2m, for connecting and for each call |
| `platform.crypto.entity-keys.enabled` | `false` | `true`: a wrapping key per entity for new data (section 4a). Only after `setup apply` has made the keys; no return to 1.3.0 once on |

Give secrets as files (`secret-id-file`, `token-file`) or environment variables, not in a config file under version
control. Spring's environment name of a property is its name in capitals with dots as `_` and dashes removed: for
`platform.crypto.vault.secret-id` that is `PLATFORM_CRYPTO_VAULT_SECRETID`. A wrong or missing setting stops the app at startup with a list of every problem and the property names;
no message shows a token or secret ID.

The app does **not** call Vault at startup, so a Vault outage never stops it from starting: it shows in the health
endpoint, and each operation that needs a key fails with its `CRYPTO_…` code. The one exception is the entity keys
check (section 4a), which reads each active entity's key at start; there too only a missing key stops the start.

## 3. Health

`/actuator/health/keyService`: `UP` or `DOWN`, the key service kind (`vault-transit`) and, when down, the code
(`CRYPTO_KEY_SERVICE_UNREACHABLE`, `CRYPTO_KEY_SERVICE_SEALED`, `CRYPTO_KEY_SERVICE_TLS`, `CRYPTO_LOGIN_REFUSED`,
`CRYPTO_PERMISSION_DENIED`, …) with a short reason. Never an address with credentials, a token or a key.

## 4. Rotation

Rotating a customer's wrapping key (`transit/keys/customer-<hex>/rotate`, with the set-up policy) is safe at any time:
new data uses the new version and every older version still opens. Before switching an old version off
(`min_decryption_version`), the app rewraps what uses it (`FieldValues.rewrap` per record; `ValueCipher.rewrap`,
`StreamCipher.rewrap`).

**Switching old versions off** (since 1.4.0) goes only through the app's raise command (`KeyVersionRaise`), with a
login that has only `platform-crypto-raise`. It asks for the new lowest version, the date the last complete rewrap
ended and the backup retention (30 to 90 days, the installation's own: the app's command reads it from the
installation's setting, `platform.erase-log.backup-retention-days` where the erase log is used, and does not ask for
it, so a raise cannot count 30 days while backups are kept 90), and refuses while any store still holds data
under an older version or items of unknown version (`CRYPTO_KEY_VERSION_IN_USE`, `CRYPTO_KEY_VERSIONS_UNKNOWN`), and
until the backups from before the rewrap have expired (`CRYPTO_RAISE_INSIDE_BACKUP_RETENTION`): those backups hold
the old wrapped keys. Uploaded client certificates are never rewrapped; they keep their version until replaced.

**The daily check `key-versions`** (with platform-monitoring): DOWN with `CRYPTO_KEY_VERSION_CUT_OFF` when a key's
lowest version is above what stored data still uses (raised in Vault directly, for example: lower it back), and
HAVING_PROBLEMS with `CRYPTO_KEY_VERSIONS_UNKNOWN` when a store cannot answer or holds records written before 1.4.0
whose version is not recorded yet (a rewrap records it). The app names its stores as `KeyVersionsInUse` beans: case
fields (`FieldValues.keyVersionsInUse()`), uploaded certificates (`CredentialKeyVersions`) and its own tables.

Limits: an administrator can still change `min_decryption_version` in Vault directly (the daily check finds it); a
raise can be undone in Vault (`min_decryption_version` lowered again) as long as nobody trimmed the old versions. The fingerprint key is normally never rotated; if it is, search keeps finding values
fingerprinted with older versions.

## 4a. A wrapping key per entity (`platform.crypto.entity-keys.enabled`)

Off by default: every entity's data stays under the customer's wrapping key, as in 1.3.0. Switched on, new sensitive
data of an entity is sealed under that entity's own wrapping key (`customer-<hex>-e-<entity hex>`); the fingerprint key
stays one per customer. Older data stays readable under the customer's key until the app moves it (`rewrap` with the
entity as the target).

In this order:

1. Give the app's policy `update` on `transit/encrypt/customer-*` (section 1), for the move. It never creates a key.
2. Run `setup apply` with the licence (`docs/install/setup.md`). It makes the key of every licensed entity and lists
   each one (`create` / `unchanged   entity key ENT-…`).
3. Set `platform.crypto.entity-keys.enabled=true` and start the app.

**One way:** no return to 1.3.0 after switching on, because 1.3.0 cannot read data under an entity's key, and once
data is under entity keys the switch stays on: switched off, that data is refused (`CRYPTO_WRONG_ENTITY`).

When it is on, the app checks twice that no entity is used without its key:

- **At start**, when the identity tables are the app's (`platform-identity-jdbc` on the classpath, or the app's own
  `EntityStore` bean): an ACTIVE entity without a key stops the start with `CRYPTO_ENTITY_KEY_MISSING_AT_START`,
  naming the slot IDs. A key service that cannot be reached does not stop the start; it shows in the health endpoint.
- **When an entity is activated or resumed**: the app's `SlotActivation` refuses with `ENTITY_NOT_READY` and the
  reason while the entity's key is missing (`docs/install/identity.md` section 4).

An app without identity's tables has only the second check. A key service without keys per entity (one of the app's
own) stops the start with `CRYPTO_ENTITY_KEYS_UNSUPPORTED` when the switch is on; it never falls back to the
customer's key.

## 5. Customer exit: destroying the customer's keys

When a customer leaves, destroying their keys (the two keys and every entity's key) makes all their data unreadable
everywhere, including every backup
of the app's database. **This cannot be undone.** It is a step of the offboarding runbook; its result is the data for
the offboarding certificate.

1. Agree the date with the customer, and that their data will not be needed again.
2. Get a Vault login with **only** the `platform-crypto-offboard` policy, for this run only. A login without it (the
   set-up policy, the runtime policy) is refused with `CRYPTO_PERMISSION_DENIED` and nothing is changed; so is a run
   whose rights Vault cannot report.
   Set it in the environment, as for the setup command:

   | Variable | |
   |---|---|
   | `PLATFORM_SETUP_VAULT_ADDR` | required, Vault's address |
   | `PLATFORM_SETUP_VAULT_NAMESPACE` | optional (Vault Enterprise / HCP) |
   | `PLATFORM_SETUP_VAULT_TOKEN`, or `PLATFORM_SETUP_VAULT_TOKEN_FILE`, or `PLATFORM_SETUP_VAULT_ROLE_ID` + `PLATFORM_SETUP_VAULT_SECRET_ID` | **exactly one** login; none or more than one is `CRYPTO_SETTINGS_INVALID` |
   | `PLATFORM_SETUP_VAULT_APPROLE_MOUNT` | AppRole only, default `approle` |
   | `PLATFORM_SETUP_VAULT_TRANSIT_MOUNT` | default `transit` |
   | `PLATFORM_SETUP_VAULT_KEY_PREFIX` | default `customer-` (the same as the app's `key-prefix`) |
3. Run, from the product's distribution:

   ```
   crypto destroy-customer-keys --tenant-id TEN-… --operator "Your Name" --backup-retention-days 35
   ```

   `--backup-retention-days` is the installation's backup retention (30 to 90, default 35; the same number as
   `platform.erase-log.backup-retention-days`).

   It asks you to type the tenant ID again. For a run without a console (a script), give it as
   `--confirm TEN-…` instead. If it is missing (`CRYPTO_DESTROY_NOT_CONFIRMED`) or different
   (`CRYPTO_DESTROY_CONFIRMATION_WRONG`), nothing is destroyed. Codes: `docs/errors/platform-error-codes.md`.
4. Keep the result file (`customer-keys-destroyed-<tenant>-<time>.json`; or give `--result-out`) with the offboarding
   records. It lists the customer, each of its keys (role `WRAPPING`, `FINGERPRINT`, `ENTITY_WRAPPING` per entity)
   with its versions, the date and time, and who ran it. No secrets.
   It carries the two dates for the certificate: **live data destroyed on** (`liveDataDestroyedOn`) and
   **unreadable everywhere, including backups, from** (`unreadableEverywhereFrom` = that day + the backup
   retention). The command prints both.
5. Revoke the Vault login.
   **If the run stopped half-way** (for example the network failed after the first key), run it again with a new
   `--result-out`: a key that is already gone is reported `ABSENT`, the other one is destroyed. Keep **both** result
   files: the first holds the version of the key destroyed then, the second the rest (P044).
6. **Vault backups:** Vault snapshots taken before the run still hold the keys until they expire. The second date
   holds only if snapshot retention is at most the backup retention (section 6).

The running app's login cannot do this (its policy has only `read` on the keys).

## 6. Key service backups (Vault snapshots)

Keep Vault's snapshots (and any other backup of Vault's storage) for **at most the backup retention** of the app's
database: 35 days by default, the same number as `platform.erase-log.backup-retention-days` and the
`--backup-retention-days` of `crypto destroy-customer-keys`.

- A snapshot taken before a customer's keys were destroyed still holds those keys. Restoring it would make that
  customer's database backups readable again.
- With snapshot retention at most the backup retention, the last snapshot holding the keys expires no later than the
  last database backup taken before the destruction. That day is the certificate's "unreadable everywhere, including
  backups, from" date.
- If snapshots must be kept longer, pass that longer number as `--backup-retention-days` (up to 90), so the date on
  the certificate is true.
