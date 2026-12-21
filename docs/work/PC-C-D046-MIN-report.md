# D-046 minimum fix on the 1.4.0 release candidate

Branch `p1/C-d046-min-fix`, cut from `release/1.4.0` (`6f0f0d6`). The freeze exception covers this fix only. The full D-046 rules are PR #139.

## Findings

Customers may share a login connection key (provider ID, issuer, audience): the schema allows it, and `idn_login_connection_one_active` is unique per customer and product only. The sign-in lookups join on that key across customers. So when two customers' ACTIVE connections match one key:

1. `find` / `activeGrants` return the entities and grants of both customers. A group name that both customers granted admits a person to the entities of both.
2. `activePlatformGrants` returns the platform grants of the customer that has any. A person of the other customer whose token carries a group of that name gets the platform role.

## Fix

`PostgresIdentityLookup` and the in-memory `Lookup` first count the customers whose ACTIVE connection for the product matches the key. If there is more than one, `find`, `activeGrants` and `activePlatformGrants` return null: the library's existing "store unreadable" answer.

- Entities: `EntityMembershipResolver` refuses with `POLICY_UNAVAILABLE`.
- Platform roles: `PlatformGroupAuthorization` refuses with `NO_ADMISSION_POLICY`.

The log line gives the number of customers and no names.

The fix adds no new type, code or schema, and no public API change (`StableApiTest` is green). One customer per key behaves as before.

## Tests

`SharedLoginKeyTest` (identity-jdbc), in memory and in Postgres as the DML-only user:

- `aSameNamedGroupInTwoCustomersOnOneKeyAdmitsNeither`: finding 1.
- `oneCustomersPlatformGroupNameGivesNoOneOnTheSharedKeyThePlatformRole`: finding 2.
- `oneCustomerOnTheKeyIsAdmittedAsBefore`: the single-customer path is unchanged.

On the unchanged candidate, the 4 refusal cases fail (both customers' entities are returned, and the platform grant crosses customers) and the 2 single-customer cases pass. With the fix, 6 of 6 pass. The full identity-core, -testkit, -jdbc and -spring suites pass, and so does `StableApiTest`.

## Release note

`platform-core-v1.4.0.md`, "Behaviour change": a fourth row.
