# platform-core 1.4.0

**Not released yet.** Notes collected while the round is open.

**Requires Spring Boot 4.2 and Java 21.** A minor release on 1.3.0.

**No other product's name or behaviour in code.**

## Behaviour change

Two security fixes change what an app does after the upgrade, as exceptions to "new settings keep today's behaviour".

| Module | Before | Now | To get the old behaviour |
|---|---|---|---|
| `platform-notifications-spring` | An app with approval types and no `ApproverCheck` bean used the recipient list as the approver list, so a person whose approver role was taken away could still decide | It does not start: `NOTIF_APPROVER_CHECK_MISSING`. Define an `ApproverCheck` | `platform.notifications.approvals.recipients-are-approvers=true` (a warning at each start) |
| `platform-monitoring-spring` | The support bundle held the settings of every imported config file whose name did not look secret | Only the app's own `application*` files in the default places, the command line and `spring.application.json`. The names of the rest are listed in `configuration-left-out.txt` | Name each file: `platform.monitoring.support-bundle.include-imports=extra.yml` |

An app whose settings file sits in an extra location (`spring.config.additional-location`, `spring.config.location`) must name that
file in `include-imports`, or support no longer sees its settings.

## New: a wrapping key per entity (`platform-crypto`, `-testkit`)

Off unless the app uses it. A `KeyScope` names a customer's own key or one entity's key; `ValueCipher`, `RecordCipher`,
`StreamCipher` and `KeyService` take it beside every 1.x call, which keeps using the customer's key. Data under an
entity's key names the entity in front of its wrapped key (`en1.<entity>.`), so another entity's data is refused before
any key is used (`CRYPTO_WRONG_ENTITY`). `rewrap` with an entity as the target moves data from the customer's key. Design:
`docs/design/entity-keys.md`.

**No return to 1.3.0 after switching on:** 1.3.0 cannot read data under an entity's key.

**Vault policies, before upgrading:**

- `platform-crypto-offboard` gets `list` on `transit/keys`. Without it, customer exit (`crypto destroy-customer-keys`)
  refuses with `CRYPTO_PERMISSION_DENIED` and destroys nothing, because it can no longer prove that no entity key is left.
- `platform-crypto-app` gets `update` on `transit/encrypt/customer-*`, for the move. It never creates a key.

Known limit: uploaded client certificates stay under the customer's key in 1.4.0.

**Switching it on** (`platform-crypto-spring`, `platform-setup`, `platform-fields`, `platform-identity-core`):

- `setup apply` makes a wrapping key for every licensed entity (existing keys left alone), listed under "Entity keys:".
- `platform.crypto.entity-keys.enabled` (default `false`) gives a `KeyScopes` bean; `FieldValues.withKeyScopes` seals
  new case field values under the entity's key. Without it, nothing changes.
- When it is on, the app does not start while an ACTIVE entity has no key (`CRYPTO_ENTITY_KEY_MISSING_AT_START`; only
  when identity's tables are the app's), and `SlotActivation` with the new `EntityReadiness` hook refuses activate and
  resume with `ENTITY_NOT_READY` and its reason. `ActivationOutcome` gains a `reason`; its 3-argument constructor stays.
- Install guide: `docs/install/crypto.md` section 4a.

**Old key versions** (`platform-crypto`, `-spring`, `platform-fields`, `platform-integration`):

- `KeyVersionsInUse`: each store says the oldest key version it still uses per key. Built in: case fields
  (`FieldValues.keyVersionsInUse()`) and uploaded certificates (`CredentialKeyVersions`); the app adds its own and
  names them all as beans.
- `KeyVersionRaise`: switching old versions off (`min_decryption_version`), wrapped by the app as its own command.
  Refused while older data or data of unknown version remains, and inside the backup retention after the last full
  rewrap. New Vault policy `platform-crypto-raise` for that run only (`min_decryption_version` and nothing else,
  proven on Vault).
- The daily check `key-versions` (with platform-monitoring): DOWN when stored data no longer opens.
- **Fields schema V4** (`V4__fields_wrap_key.sql`): two nullable columns on `fld_record` and an index, no new
  rights. Run it in the fields schema run after V3; stop 1.3.x instances first (they refuse version 4). Records
  written before count as "version not known" until the app's rewrap records them.
- New codes: `CRYPTO_KEY_VERSION_CUT_OFF`, `CRYPTO_KEY_VERSIONS_UNKNOWN`, `CRYPTO_KEY_VERSION_IN_USE`,
  `CRYPTO_RAISE_INSIDE_BACKUP_RETENTION`, `CRYPTO_RAISE_REQUEST_INVALID`. `ValueStore` gains `wrapCounts` (a default
  that an app's own store may implement); `StoredRecord` gains `wrapEntity` and `wrapVersion` (its 9-argument
  constructor stays).

## Also changed

- `platform-crypto`: `Unwrapped.isItemError` is also true for `CRYPTO_WRONG_ENTITY`. A call that passes a bare `null` as
  the customer to a method that now also takes a `KeyScope` no longer compiles (two overloads); cast it to `CustomerId`.

- `platform-errors`: `SafeText` removes the role ID and secret ID of a Vault login, by name and, under a Vault name, by their
  UUID form.
- `platform-monitoring`: `DiagnosticBundle.Inputs` has a last component `leftOutSources`; its 5-argument constructor stays. (An app that
  deconstructs `Inputs` with a record pattern adds one component.)
- SMTP through `platform.outbound.*` moved to 1.5.0.
- Build only: GreenMail 2.1.17, maven-surefire-plugin 3.7.0.
