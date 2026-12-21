# D-046 minimum fix: 1.4.1

Branch `p1/C-d046-min-fix`, PR #141 into `release/1.4.1`. That branch was made from the tag `platform-core-v1.4.0` (`ebe007c`), because 1.4.0 was published without the fix. The freeze exception covers this fix only. The full D-046 rules are PR #139.

## Findings

Customers may share a login connection key (provider ID, issuer, API audience) per product. The schema allows it: `idn_login_connection_one_active` is unique per customer and product only. The sign-in lookups joined on that key across customers. So, with two customers' ACTIVE connections on one key:

1. `find` / `activeGrants` return both customers' entities and grants, so a group name that both granted admits a person to both.
2. `activePlatformGrants` returns the platform grants of the customer that has any. A person of the other customer with a group of that name gets the platform role.
3. `findActive` (the single-entity binding) binds the person to the one customer with an active entity. Found while building the fix.

The way in: `LoginConnections.activate` / `rollback` and the stores' `insert` / `update` / `activate` / `rollback` let a second customer become ACTIVE on the key. `setup plan|apply` refuses a second customer in its database, but `setup identity rollback-login-connection` did not check.

## Fix

1. **The stores refuse.** Every write that leaves a connection ACTIVE (`insert`, `update`, `activate`, `rollback`) refuses another customer's key: `IllegalStateException`, nothing written, as the store's one-ACTIVE-per-customer rule already does. In Postgres the check runs inside the write's transaction, under `pg_advisory_xact_lock(hashtextextended(key, 0))`, so two customers activating one key at the same moment run one after the other, and the second is refused. The in-memory store does the same.
2. **`LoginConnections` names it.** `activate` and `rollback` check first and refuse with the new `IDN_CONNECTION_KEY_IN_USE` (message, cause, fix, catalogue, `code-names.txt`). They use the new `LoginConnectionStore.keyActiveForAnotherCustomer`. Its default throws, and a store that cannot tell is treated as "in use", so an app's own store must implement it (release note).
3. **The lookups refuse data from before.** In `PostgresIdentityLookup`, each of `find`, `activeGrants`, `activePlatformGrants` and `findActive` reads, in the same statement as its rows, how many customers' ACTIVE connections have the key. It is one statement, so there is one snapshot and no window (A's should). On more than one, the first three return null (the library refuses: `POLICY_UNAVAILABLE` / `NO_ADMISSION_POLICY`) and `findActive` finds none. The log line gives the count, no names. The in-memory `Lookup` does the same, though its store can no longer reach that state.
4. **Setup rollback** refuses with `SETUP_OTHER_CUSTOMER_INSTALLED` and a line naming the reason.

No schema change. API record: 4 lines added (the store method on the interface and the two stores, and the enum constant), none changed. The release note `docs/releases/platform-core-v1.4.1.md` has the behaviour changes and a query that finds shared keys before upgrading.

## Tests (first)

`SharedLoginKeyTest` (identity-jdbc), as the DML-only user in Postgres, and in memory where the case exists there:

- Data from before (Postgres; the schema owner writes the shared key, as the stores no longer can): `aSameNamedGroupInTwoCustomersOnOneKeyAdmitsNeither`, `oneCustomersPlatformGroupNameGivesNoOneOnTheSharedKeyThePlatformRole`, `theBindingLookupBindsNoOneWhenTwoCustomersShareTheKey`. All three fail on 1.4.0 (both customers' entities, the platform grant across customers, the binding to the other customer).
- Control, both stores: `oneCustomerOnTheKeyIsAdmittedAsBefore`.
- Stores, both: `insertingAnActiveConnectionOnAnotherCustomersKeyIsRefused`, `movingAnActiveConnectionOntoAnotherCustomersKeyIsRefused`, `theStoresActivateRefusesAnotherCustomersKey`, `theStoresRollbackRefusesAKeyAnotherCustomerHasTakenMeanwhile`. All 8 failed before step 1 was written.
- `LoginConnections`, both stores: `activationRefusesAKeyAnotherCustomerHasActive`, `rollbackRefusesAKeyAnotherCustomerHasTakenMeanwhile`. On 1.4.0 they do not compile (new code).
- `aStoreThatCannotTellRefusesActivation`.

`SetupIdentityChangesTest.theRollbackCommandRefusesAKeyAnotherCustomerHasTakenMeanwhile` (A's note 2): the app adds another customer on the earlier connection's key; the rollback command refuses with `SETUP_OTHER_CUSTOMER_INSTALLED`, and the current connection stays.

Results: `SharedLoginKeyTest` 18 of 18. Suites: identity-core 123, identity-testkit 21, identity-jdbc 94, identity-spring 31 (2 skipped, as before), platform-setup 57 (1 skipped, as before), platform-error-catalogue 15, platform-app-check 26 of 27. The one failure is `SetupJarTest`: it needs the jar that `mvn verify` packages, and CI runs it.

## Not in this fix

- A database rule (unique index) for one customer per key: a schema change, left for after.
- The full D-046 rules (#139).
