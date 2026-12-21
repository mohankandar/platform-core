# platform-core 1.4.1

**Requires Spring Boot 4.2 and Java 21.** A security fix on 1.4.0. Every module has the same version. Import `platform-bom`
1.4.1. Published to GitHub Packages, `https://maven.pkg.github.com/mohankandar/platform-core`.

**Use 1.4.1.** 1.4.0 (withdrawn), **1.3.0 and earlier releases** admit a person into another customer's entities, and
give them the other customer's staff role, when two customers' login connections share one key (below). Every app on an
earlier release moves to 1.4.1.

## Security fix: one customer per login connection key (`platform-identity-core`, `-jdbc`, `-testkit`, `platform-setup`)

A login connection key is the provider ID, issuer and API audience of an ACTIVE login connection for a product. Up to and including 1.4.0,
two customers in one database could each have an ACTIVE connection with the same key. A person signing in through that key
was then offered both customers' entities for a group name both had granted. One customer's platform grants applied to the
other's people, and the single-entity binding could bind the person to the other customer's entity. On premises, with one
customer per installation, this cannot happen. It can on a hosted installation.

## Behaviour change

| Module | Before | Now | To get the old behaviour |
|---|---|---|---|
| `platform-identity-jdbc`, `platform-identity-testkit` (stores) | A second customer's connection could become ACTIVE on a key another customer had ACTIVE (`insert`, `update`, `activate`, `rollback`) | Refused (`IllegalStateException`, nothing written). In Postgres, under a transaction-scoped advisory lock on the key, so two customers' writes on one key never both pass. The issuer is compared with scheme and host in lower case, without the default port and trailing slashes | None |
| `platform-identity-core` (`LoginConnections`) | `activate` and `rollback` made such a connection ACTIVE | Refused with `IDN_CONNECTION_KEY_IN_USE`; nothing switched. Give each customer its own app registration (API audience) or issuer | None |
| `platform-identity-jdbc`, `platform-identity-testkit` (sign-in lookups) | With two customers' ACTIVE connections on one key (data written before 1.4.1), the lookups joined both customers' entities and grants | Sign-in through that key is refused (`POLICY_UNAVAILABLE`, platform roles `NO_ADMISSION_POLICY`), and the binding lookup finds none, until each customer has its own key. The count and the rows come from one statement. One customer per key works as before | None |
| `platform-setup` (`setup identity rollback-login-connection`) | Went back to an earlier connection whose key another customer now had | Refused: `SETUP_OTHER_CUSTOMER_INSTALLED`. `setup plan` / `apply` already refused a second customer | None |
| An app's own `LoginConnectionStore` | — | It implements the new `keyActiveForAnotherCustomer(LoginConnection)`. Until it does, `LoginConnections.activate` and `rollback` refuse with `IDN_CONNECTION_KEY_IN_USE` (a store that cannot tell is treated as "in use") | Implement the method |

**Matching follows OIDC.** At sign-in, the token's `iss` is matched exactly against the connection's issuer, as OpenID Connect
requires; nothing is merged or widened. The normalised issuer (scheme and host in lower case, without the default port and
trailing slashes; the path keeps its case) is used only to refuse a second customer on an issuer written differently. It can
only block a connection, never admit a person. E-mail addresses and names are never part of the key.

## Database schema: identity version 7

`V7__one_customer_per_login_key.sql` (location `db/platform/identity`, run by the identity schema step as before):

- `idn_login_connection.issuer_key`: the normalised issuer, computed by the database (a generated column; the app's user
  never writes it, no new rights).
- `idn_login_connection_one_key`: a partial unique index over (product, provider ID, `issuer_key`, API audience) where the
  status is ACTIVE. The database itself refuses a second customer on a key, whatever writes it. The stores' advisory lock
  and checks stay, for the clear `IDN_CONNECTION_KEY_IN_USE` and `IllegalStateException`.
- **When a key is already shared, the step stops** with "identity schema version 7: N login connection key(s) are ACTIVE
  for more than one customer". Nothing is changed and no customer is picked. Give each of those customers its own
  connection, then run the step again. The app refuses to start at version 6 (`IDN_VERSION_OLDER`) until then.

The stores also refuse an ACTIVE write in a transaction under REPEATABLE READ (`IllegalStateException`), where their check
could read data older than the lock. READ COMMITTED (the default) and SERIALIZABLE are accepted.

Before upgrading a hosted installation, check that no key is shared:

```sql
select product_code, provider_id, lower(issuer_uri) as issuer, api_audience, count(distinct tenant_id)
from idn_login_connection where status = 'ACTIVE'
group by 1, 2, 3, 4 having count(distinct tenant_id) > 1;
```

Each row it returns is a key the schema step will stop on. Give each of those customers its own connection first. (The
query compares the issuer in lower case. The step also ignores the default port and trailing slashes, and names how many
keys are shared.)

## New

- `ConnectionOutcome.Result.IDN_CONNECTION_KEY_IN_USE` (message, cause and fix in the catalogue).
- `LoginConnectionStore.keyActiveForAnotherCustomer(LoginConnection)`, implemented by `PostgresLoginConnectionStore` and
  `InMemoryIdentityStore`.

No other change from 1.4.0.
