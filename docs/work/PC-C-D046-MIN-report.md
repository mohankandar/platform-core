# D-046 minimum fix: 1.4.1

Branch `p1/C-d046-min-fix`, PR #141 into `release/1.4.1`. That branch was made from the tag `platform-core-v1.4.0` (`ebe007c`), because 1.4.0 was published without the fix. The freeze exception covers this fix only. The full D-046 rules are PR #139.

## Findings

Customers may share a login connection key (provider ID, issuer, API audience) per product. The schema allows it: `idn_login_connection_one_active` is unique per customer and product only. The sign-in lookups joined on that key across customers. So, with two customers' ACTIVE connections on one key:

1. `find` / `activeGrants` return both customers' entities and grants, so a group name that both granted admits a person to both.
2. `activePlatformGrants` returns the platform grants of the customer that has any. A person of the other customer with a group of that name gets the platform role.
3. `findActive` (the single-entity binding) binds the person to the one customer with an active entity. Found while building the fix.

The way in: `LoginConnections.activate` / `rollback` and the stores' `insert` / `update` / `activate` / `rollback` let a second customer become ACTIVE on the key. `setup plan|apply` refuses a second customer in its database, but `setup identity rollback-login-connection` did not check.

## Fix

1. **The stores refuse.** Every write that leaves a connection ACTIVE (`insert`, `update`, `activate`, `rollback`) refuses another customer's key: `IllegalStateException`, nothing written, as the store's one-ACTIVE-per-customer rule already does. In Postgres the check runs inside the write's transaction, under `pg_advisory_xact_lock(hashtextextended(key, 0))`, so two customers activating one key at the same moment run one after the other, and the second is refused. The issuer is compared normalised (E's case 12): scheme and host in lower case, the default port dropped, trailing slashes ignored. The path keeps its case, since another path is another issuer (RFC 3986). The advisory lock uses the same normalised key. The in-memory store does the same.
2. **`LoginConnections` names it.** `activate` and `rollback` check first and refuse with the new `IDN_CONNECTION_KEY_IN_USE` (message, cause, fix, catalogue, `code-names.txt`). They use the new `LoginConnectionStore.keyActiveForAnotherCustomer`. Its default throws, and a store that cannot tell is treated as "in use", so an app's own store must implement it (release note).
3. **The lookups refuse data from before.** In `PostgresIdentityLookup`, each of `find`, `activeGrants`, `activePlatformGrants` and `findActive` reads, in the same statement as its rows, how many customers' ACTIVE connections have the key. It is one statement, so there is one snapshot and no window (A's should). On more than one, the first three return null (the library refuses: `POLICY_UNAVAILABLE` / `NO_ADMISSION_POLICY`) and `findActive` finds none. The log line gives the count, no names. The in-memory `Lookup` does the same, though its store can no longer reach that state.
4. **Setup rollback** refuses with `SETUP_OTHER_CUSTOMER_INSTALLED` and a line naming the reason.

5. **The database refuses too (owner, 22:37): schema version 7.** `issuer_key` is a generated column holding the normalised issuer, with the same rule as the stores' Java. `idn_login_connection_one_key` is a partial unique index over (product, provider, `issuer_key`, audience) where ACTIVE. The step first counts keys already ACTIVE for more than one customer; if there are any, it raises an exception and changes nothing (no customer is picked). `IdentitySchema.VERSION` = 7. The SQL file is pinned in `ReleasedSqlFilesTest`; the identity install guide lists it.
6. **Isolation (A's point 2).** After taking the lock, the store's guard reads `transaction_isolation` and refuses under REPEATABLE READ. READ COMMITTED sees the other writer; SERIALIZABLE fails one of the two; the index is the backstop either way.
7. **Normalisation follows OIDC (owner).** At sign-in, the token's issuer is matched exactly; the normalised form is used only to refuse. So the lookups' customer count stays on the exact issuer (A's point 1): a token carries one exact issuer, so it matches one customer's connections, and the normalised rule keeps a second customer off near-identical issuers.

API record: 4 lines added (the store method on the interface and the two stores, and the enum constant), none changed. The release note `docs/releases/platform-core-v1.4.1.md` has the behaviour changes and a query that finds shared keys before upgrading.

## Tests (first)

`SharedLoginKeyTest` (identity-jdbc), as the DML-only user in Postgres, and in memory where the case exists there:

- Data from before (Postgres; the schema owner writes the shared key, as the stores no longer can): `aSameNamedGroupInTwoCustomersOnOneKeyAdmitsNeither`, `oneCustomersPlatformGroupNameGivesNoOneOnTheSharedKeyThePlatformRole`, `theBindingLookupBindsNoOneWhenTwoCustomersShareTheKey`. All three fail on 1.4.0 (both customers' entities, the platform grant across customers, the binding to the other customer).
- Control, both stores: `oneCustomerOnTheKeyIsAdmittedAsBefore`.
- Stores, both: `insertingAnActiveConnectionOnAnotherCustomersKeyIsRefused`, `movingAnActiveConnectionOntoAnotherCustomersKeyIsRefused`, `theStoresActivateRefusesAnotherCustomersKey`, `theStoresRollbackRefusesAKeyAnotherCustomerHasTakenMeanwhile`. All 8 failed before step 1 was written.
- `LoginConnections`, both stores: `activationRefusesAKeyAnotherCustomerHasActive`, `rollbackRefusesAKeyAnotherCustomerHasTakenMeanwhile`. On 1.4.0 they do not compile (new code).
- `aStoreThatCannotTellRefusesActivation`.
- Schema version 7: `theDatabaseRefusesASecondCustomerOnAKeyWrittenDifferently` (owner's SQL, bypassing the stores), `theKeyColumnIsTheNormalisedIssuer`, `theSchemaStepStopsWithoutChangingAnythingWhenAKeyIsAlreadyShared`. The lookup cases with data from before now run on a version 6 database, the only place that state can exist.
- `anActiveWriteUnderRepeatableReadIsRefused`.
- The owner's negative cases, both stores:
  - `aDraftOrValidatedConnectionOnAnotherCustomersKeyNeverBecomesActive` (creation and modification: `update` and `updateTested` straight to ACTIVE, `activate`);
  - `anIssuerWrittenDifferentlyIsTheSameKey` (trailing slash, host and scheme in capitals, `:443`; another path case is another issuer). Red on `868186b`, which compared the issuer as text;
  - `eachCustomersConnectionReachesOnlyThatCustomer` (tenant mapping: another customer's grants and platform grant on the same issuer reach nothing through this customer's connection);
  - `onASingleCustomerNoCustomerGroupGetsThePlatformRole` (staff escalation on one customer: groups named like the staff group, in capitals or with spaces, give no platform role, and an entity group mapped to the platform role is refused). Green on 1.4.0 too: they stay as guards.

`SetupIdentityChangesTest.theRollbackCommandRefusesAKeyAnotherCustomerHasTakenMeanwhile` (A's note 2): the app adds another customer on the earlier connection's key; the rollback command refuses with `SETUP_OTHER_CUSTOMER_INSTALLED`, and the current connection stays.

Results (clean build): `SharedLoginKeyTest` 32 of 32. Suites: identity-core 123, identity-testkit 21, identity-jdbc 108, identity-spring 31 (2 skipped, as before), platform-setup 56, platform-error-catalogue 15 (`ReleasedSqlFilesTest` with V7 pinned), platform-monitoring-testkit 20, platform-app-check 26 of 27. The one failure is `SetupJarTest`: it needs the jar that `mvn verify` packages, and CI runs it.

## A's last pass (23:07): one rule

- **SHOULD 1, done:** the rule is written once, as the immutable SQL function `idn_issuer_key(text)` in V7 (still unreleased, so changed in place; `search_path` pinned like every function of the schema). The generated column, the Postgres store's check (`issuer_key = idn_issuer_key(?)`) and its advisory-lock key all use it; the store's Java normalisation is gone. The in-memory store applies the same regular expressions. `theInMemoryStoreAppliesTheDatabasesIssuerRule` compares the two over 20 spellings, A's three included. On A's cases: an issuer whose host `java.net.URI` cannot read (an underscore) is already refused by `LoginConnection`, so it is never stored; a user part and `:0443` are now kept by both. `theDatabaseStoreUsesTheDatabasesIssuerRule` checks the Postgres store.
- **SHOULD 2:** setup 56 is the right number. The earlier 57 (1 skipped) included a stale `DemoFilesGenerator` report from a target folder that had not been cleaned. That class is not run by default (not a `*Test` name, and enabled only by a system property). Both counts include the new rollback test.
- Old-data cases now use a migrated database with the one-key index dropped (as E did); the schema-step case goes back to version 6 itself (drops the column and the function), then runs V7.

## Not in this fix

- A database rule (unique index) for one customer per key: a schema change, left for after.
- The full D-046 rules (#139).
