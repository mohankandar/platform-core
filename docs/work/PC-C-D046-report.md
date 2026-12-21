# PC-C-D046 report: a signed-in person belongs to the one customer of their connection

D-046, the generic platform-core rules (design chat 21:14), without the login hub: no organization claim, no
`idn_hub_organization`. Additive; today's classes and the direct-OIDC path for a single customer are unchanged.

## The finding in today's code

The schema lets customers share an issuer (`V1__identity.sql`: "the issuer is not unique across customers"). The
sign-in lookups (`PostgresIdentityLookup`, the in-memory `Lookup`) join candidates and grants on the connection key
(provider ID, issuer, audience) only, across customers. So when two customers' ACTIVE connections share a key:

1. a group name granted by both customers admits a person into both customers' entities (the hub proof's check 2);
2. a group name one customer grants a platform role gives that role to anyone behind the issuer with that group
   name, from any customer (check 8). The platform lookup already refuses when *two* customers have platform
   grants for the key, but not when only one has them.

Both are shown on today's classes in the new tests, so the tests fail if either comes back unguarded.

## The rule

**A connection key belongs to exactly one customer.** identity-core `admission`:

- SPI `ConnectionCustomers.customersOf(ConnectionKey)`: the tenant IDs whose ACTIVE connection for the product
  matches the key exactly; empty for none or a blank provider ID or audience; `null` when unreadable.
- SPI `CustomerEntities.entitiesOf(tenantId)`: that customer's ACTIVE entities; `null` when unreadable.
- `ConnectionCustomerAdmission(EntityMembershipResolver, PlatformGroupAuthorization, ConnectionCustomers,
  CustomerEntities, AdmissionSettings)`:
  - `customerOf(issuer)`: the one customer, `null` for none;
  - `authorizedEntities(issuer, groups)`: today's answer cut to that customer's own entities;
  - `platformRoles(issuer, groups)`: today's answer, only after the one-customer check.
  - More than one customer: new reason `CONNECTION_NOT_UNIQUE` (REFUSED, 403, the family's neutral message; the fix
    says to give each customer its own app registration or realm). Unreadable: `POLICY_UNAVAILABLE`. No ACTIVE
    connection: nothing admitted. No message names a customer, group or issuer (tested).
- Stores, SELECT only, no schema change: `jdbc.PostgresConnectionCustomers` and
  `InMemoryIdentityStore.connectionCustomers(product)`. New types rather than new interfaces on
  `PostgresIdentityLookup` / `Lookup`, so that their recorded API lines stay as they were in 1.0.0.

With one customer per connection, as the setup command and the login-connection screen make them, the answers are
today's. Who uses it: an app calls `ConnectionCustomerAdmission` instead of the two classes; the Spring wiring stays
the app's (the frozen part), so nothing changes in an app until it chooses to.

## Tests (first)

- `ConnectionCustomerAdmissionTest` (identity-core, 7): both findings on today's classes and refused by the new one;
  one customer as today; another customer's entity returned by a store is cut; no connection; each store unreadable;
  the refusal names no customer, group or issuer.
- `ConnectionCustomerAdmissionStoresTest` (identity-jdbc, 6: in memory and Postgres as the DML-only user): two made-up
  customers on one issuer key with the same group name and with one customer's platform group; one customer on its
  own key; another audience; a blank provider.
- Green locally: identity-core, -testkit, -jdbc, identity-spring, setup, catalogue (regenerated, `code-names.txt` +1),
  API record (written, 18 lines), app check (all but `SetupJarTest`, which needs the packaged jar of `mvn verify`;
  CI runs it), guard.

## Not in this item

- The release-note line goes into `platform-core-v1.5.0.md` once A's release has made it.
- An app's switch to the new class, and the hub with an organization claim (on hold).
