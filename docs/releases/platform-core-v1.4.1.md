# platform-core 1.4.1

**Requires Spring Boot 4.2 and Java 21.** A security fix on 1.4.0. Every module has the same version. Import `platform-bom`
1.4.1. Published to GitHub Packages, `https://maven.pkg.github.com/mohankandar/platform-core`.

**Use 1.4.1.** 1.4.0 (withdrawn), **1.3.0 and earlier releases** admit a person into another customer's entities, and
give them the other customer's staff role, when two customers' login connections share one key (below). They also grant
roles to group **names**, which anyone who manages the customer's directory groups can create, rename or reuse (below).
Every app on an earlier release moves to 1.4.1. **This is a breaking change for grants written as names: see "Security
fix: grants match permanent group IDs only".**

## Security fix: one customer per login connection key (`platform-identity-core`, `-jdbc`, `-testkit`, `platform-setup`)

A login connection key is the provider ID, issuer and API audience of an ACTIVE login connection for a product. Up to and including 1.4.0,
two customers in one database could each have an ACTIVE connection with the same key. A person signing in through that key
was then offered both customers' entities for a group name both had granted. One customer's platform grants applied to the
other's people, and the single-entity binding could bind the person to the other customer's entity. On premises, with one
customer per installation, this cannot happen. It can on a hosted installation.

## Security fix: grants match permanent group IDs only (`platform-identity-core`, `-jdbc`, `-testkit`, `platform-setup`)

Up to and including 1.4.0, a grant matched any text of the token's groups claim, names included. Within one customer,
anyone who could create a group, rename a group or reuse a deleted group's name got the roles granted to that name,
platform roles over every entity included, and roles in other entities of the same customer. Since 1.4.1 a grant's group
is the login system's **permanent group ID**, never its name, and there is no setting to go back (`docs/install/identity.md`
section 6a).

**Breaking.** Before upgrading, set the login system to send permanent group IDs in the groups claim, and put those IDs in
the role mapping file; then run `setup apply --remove-unlisted-grants`. **Every grant stored before 1.4.1 stops granting
at the upgrade, whatever its text**, an ID included: the stores now keep each group ID with a mark of their own and read
and match only marked rows. The older rows are kept, are no longer listed, and go when their group is removed by name;
`setup apply` with the IDs writes the grants anew. IDs typed in another upper and lower case than the token carries
grant nothing either. A group ID is at most 197 characters.

**Known downstream consumer:** the first product app (on 1.3.0) shows and writes grants. It implements no grant lookup or
store of its own: it uses the Postgres store and lookup, so the stored mark covers it. Before it moves to 1.4.1 it must
show and write permanent group IDs, its one-time copy of grants from an older table of its own must carry IDs (the store
refuses names), and its tests that insert grant rows with SQL must write through the stores. Whether anyone else uses
the published packages is not known.

## Behaviour change

| Module | Before | Now | To get the old behaviour |
|---|---|---|---|
| `platform-identity-jdbc`, `platform-identity-testkit` (stores) | A second customer's connection could become ACTIVE on a key another customer had ACTIVE (`insert`, `update`, `activate`, `rollback`) | Refused (`IllegalStateException`, nothing written). In Postgres, under a transaction-scoped advisory lock on the key, so two customers' writes on one key never both pass. The issuer is compared with scheme and host in lower case, without the default port and trailing slashes | None |
| `platform-identity-core` (`LoginConnections`) | `activate` and `rollback` made such a connection ACTIVE | Refused with `IDN_CONNECTION_KEY_IN_USE`; nothing switched. Give each customer its own app registration (API audience) or issuer | None |
| `platform-identity-jdbc`, `platform-identity-testkit` (sign-in lookups) | With two customers' ACTIVE connections on one key (data written before 1.4.1), the lookups joined both customers' entities and grants | Sign-in through that key is refused (`POLICY_UNAVAILABLE`, platform roles `NO_ADMISSION_POLICY`), and the binding lookup finds none, until each customer has its own key. The count and the rows come from one statement. One customer per key works as before | None |
| `platform-setup` (`setup identity rollback-login-connection`) | Went back to an earlier connection whose key another customer now had | Refused: `SETUP_OTHER_CUSTOMER_INSTALLED`. `setup plan` / `apply` already refused a second customer | None |
| `platform-identity-core` (`EntityGroupAuthorization`, `PlatformGroupAuthorization`) | A claim value matched a grant holding the same text, names included | A value that holds white space, `/`, `\` or `,` (a name, a path or a directory name) never matches, even a grant holding the same text. Every other value matches only a grant holding exactly the same ID | None |
| `platform-identity-jdbc`, `platform-identity-testkit` (`GroupGrantStore`, `PlatformGrantStore`) | Stored any group text | Adding a grant whose group is plainly a name is refused (`IllegalArgumentException`, nothing written). Removing old name rows works as before | None |
| `platform-identity-jdbc` (stores and sign-in lookups) | A row granted whatever its text | Each group ID is stored with the stores' own mark, and only marked rows are listed and matched: a row written before 1.4.1, or inserted with SQL, grants nothing whatever its text. Such rows are kept; removing their group removes them. No schema change | None |
| `platform-setup` (role mapping file) | Any group text was stored | A group that is plainly a name or a path refuses the file: `SETUP_GROUP_NOT_AN_ID`, with the lines; nothing written. The demo files use made-up group IDs | None |
| An app's own `EntityGroupGrants` / `PlatformGroupGrants` | Keys of any text granted | The mark lives in platform-core's Postgres stores only. An app's own implementation is trusted code: its keys must be permanent group IDs, never names (the interfaces' contract). A key `GroupId` refuses never matches, but a name without a space, `/`, `\` or `,` would still grant | Return IDs only |
| Apps that show or write grants | — | Write permanent IDs through the stores (`GroupId.require` refuses names); show the ID on grant screens, with a name only as a label | None |
| Scripts or tests that write `idn_group_grant` / `idn_platform_grant` with SQL | Those rows granted | They grant nothing. Write grants through `setup apply` or the stores | None |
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
- `GroupId` (`platform-identity-core`, package `com.documentplatform.identity.admission`): `problem`, `isAllowed`,
  `require`, `MAX_LENGTH`. It only refuses what is plainly a name; it never makes a value trusted.
- `SetupRefusal.SETUP_GROUP_NOT_AN_ID` (message, cause and fix in the catalogue).
- `LoginConnectionStore.keyActiveForAnotherCustomer(LoginConnection)`, implemented by `PostgresLoginConnectionStore` and
  `InMemoryIdentityStore`.

No other change from 1.4.0.
