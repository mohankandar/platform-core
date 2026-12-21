# D-046 minimum fix on the 1.4.0 release candidate

Branch `p1/C-d046-min-fix`, cut from `release/1.4.0` (`6f0f0d6`). The freeze exception covers this fix only. The full D-046 rules are PR #139.

## Findings

Customers may share a login connection key (provider ID, issuer, audience): the schema allows it, and `idn_login_connection_one_active` is unique per customer and product only. The sign-in lookups join on that key across customers. So when two customers' ACTIVE connections match one key:

1. `find` / `activeGrants` return the entities and grants of both customers. A group name that both customers granted admits a person to the entities of both.
2. `activePlatformGrants` returns the platform grants of the customer that has any. A person of the other customer whose token carries a group of that name gets the platform role.

## Fix

`PostgresIdentityLookup` and the in-memory `Lookup` first count the customers whose ACTIVE connection for the product matches the key. If there is more than one, `find`, `activeGrants` and `activePlatformGrants` return null: the library's existing "store unreadable" answer. `findActive` (the single-entity binding) finds none. Before the fix it bound the person to the one customer that had an active entity.

- Entities: `EntityMembershipResolver` refuses with `POLICY_UNAVAILABLE`.
- Platform roles: `PlatformGroupAuthorization` refuses with `NO_ADMISSION_POLICY`.

The log line gives the number of customers and no names.

The fix adds no new type, code or schema, and no public API change (`StableApiTest` is green). One customer per key behaves as before.

## Fix, part 2: activation refuses the key

As the design chat's 21:30 line asked: a connection does not become ACTIVE while another customer's ACTIVE connection for the product has the same provider ID, issuer and API audience.

- `LoginConnections.activate` and `rollback` refuse with the new code `IDN_CONNECTION_KEY_IN_USE` (`ConnectionOutcome.Result`, with message, cause and fix; catalogue regenerated; `code-names.txt`). Nothing is switched.
- The check is the new `LoginConnectionStore.keyActiveForAnotherCustomer`, implemented by the Postgres and in-memory stores. Its default throws, and `LoginConnections` treats a store that cannot tell as "in use", so it refuses (fail closed).
- The setup command: `setup plan|apply` already refuses a second customer in its database (`SETUP_OTHER_CUSTOMER_INSTALLED`, preflight), so it cannot create the shared key. `setup identity rollback-login-connection` now checks the key too, with the same `SETUP_OTHER_CUSTOMER_INSTALLED` code and a line naming the reason. **No test of its own**: it is only reachable when the app has added another customer to the setup command's database.
- No schema change. Two activations by different customers at the same moment can both pass the check. The part-1 refusal in the lookups is the fail-closed backstop for that, and for data that already exists.
- API record: 4 lines added (the store method on the interface and the two stores, and the enum constant). No line changed.

## Tests

`SharedLoginKeyTest` (identity-jdbc), in memory and in Postgres as the DML-only user:

- `aSameNamedGroupInTwoCustomersOnOneKeyAdmitsNeither`: finding 1.
- `oneCustomersPlatformGroupNameGivesNoOneOnTheSharedKeyThePlatformRole`: finding 2.
- `oneCustomerOnTheKeyIsAdmittedAsBefore`: the single-customer path is unchanged.
- `activationRefusesAKeyAnotherCustomerHasActive`: refused, the draft stays VALIDATED, and the customer's own audience then activates.
- `rollbackRefusesAKeyAnotherCustomerHasTakenMeanwhile`: refused while the other customer holds the key, and rolled back once it has moved.
- `aStoreThatCannotTellRefusesActivation`: a store without the check refuses.
- `theBindingLookupBindsNoOneWhenTwoCustomersShareTheKey`: red on the candidate (bound to customer ONE's entity), green with the fix.

Part 2's tests use the new code, so on the candidate they do not compile (red). Part 1: on the unchanged candidate, the 4 refusal cases fail (both customers' entities are returned, and the platform grant crosses customers) and the 2 single-customer cases pass. With both parts, `SharedLoginKeyTest` passes 13 of 13. The full identity-core, -testkit, -jdbc and -spring suites pass, and so do platform-setup, platform-error-catalogue and platform-app-check, except `SetupJarTest` (it needs the jar that `mvn verify` packages; CI runs it).

## Release note

`platform-core-v1.4.0.md`, "Behaviour change": a fourth row.
