# platform-core 1.4.1

**Requires Spring Boot 4.2 and Java 21.** A security fix on 1.4.0. Every module has the same version. Import `platform-bom`
1.4.1. Published to GitHub Packages, `https://maven.pkg.github.com/mohankandar/platform-core`.

**Use 1.4.1, not 1.4.0.** 1.4.0 admits a person into another customer's entities when two customers' login connections
share one key (below).

## Security fix: one customer per login connection key (`platform-identity-core`, `-jdbc`, `-testkit`, `platform-setup`)

A login connection key is the provider ID, issuer and API audience of an ACTIVE login connection for a product. Up to 1.4.0,
two customers in one database could each have an ACTIVE connection with the same key. A person signing in through that key
was then offered both customers' entities for a group name both had granted. One customer's platform grants applied to the
other's people, and the single-entity binding could bind the person to the other customer's entity. On premises, with one
customer per installation, this cannot happen. It can on a hosted installation.

## Behaviour change

| Module | Before | Now | To get the old behaviour |
|---|---|---|---|
| `platform-identity-jdbc`, `platform-identity-testkit` (stores) | A second customer's connection could become ACTIVE on a key another customer had ACTIVE (`insert`, `update`, `activate`, `rollback`) | Refused (`IllegalStateException`, nothing written). In Postgres, under a transaction-scoped advisory lock on the key, so two customers' writes on one key never both pass | None |
| `platform-identity-core` (`LoginConnections`) | `activate` and `rollback` made such a connection ACTIVE | Refused with `IDN_CONNECTION_KEY_IN_USE`; nothing switched. Give each customer its own app registration (API audience) or issuer | None |
| `platform-identity-jdbc`, `platform-identity-testkit` (sign-in lookups) | With two customers' ACTIVE connections on one key (data written before 1.4.1), the lookups joined both customers' entities and grants | Sign-in through that key is refused (`POLICY_UNAVAILABLE`, platform roles `NO_ADMISSION_POLICY`), and the binding lookup finds none, until each customer has its own key. The count and the rows come from one statement. One customer per key works as before | None |
| `platform-setup` (`setup identity rollback-login-connection`) | Went back to an earlier connection whose key another customer now had | Refused: `SETUP_OTHER_CUSTOMER_INSTALLED`. `setup plan` / `apply` already refused a second customer | None |
| An app's own `LoginConnectionStore` | — | It implements the new `keyActiveForAnotherCustomer(LoginConnection)`. Until it does, `LoginConnections.activate` and `rollback` refuse with `IDN_CONNECTION_KEY_IN_USE` (a store that cannot tell is treated as "in use") | Implement the method |

Before upgrading a hosted installation, check that no key is shared:

```sql
select product_code, provider_id, issuer_uri, api_audience, count(distinct tenant_id)
from idn_login_connection where status = 'ACTIVE'
group by 1, 2, 3, 4 having count(distinct tenant_id) > 1;
```

Each row it returns is a key on which sign-in will be refused after the upgrade. Give each of those customers its own
connection.

## New

- `ConnectionOutcome.Result.IDN_CONNECTION_KEY_IN_USE` (message, cause and fix in the catalogue).
- `LoginConnectionStore.keyActiveForAnotherCustomer(LoginConnection)`, implemented by `PostgresLoginConnectionStore` and
  `InMemoryIdentityStore`.

No schema change. No other change from 1.4.0.
