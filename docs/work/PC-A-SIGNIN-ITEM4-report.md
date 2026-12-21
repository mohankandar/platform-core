# PC-A-SIGNIN item 4 report: customer-first admission behind a login hub

Design note `docs/design/sign-in.md` (branch `p1/A-sign-in-design`), section 4 item 4. The hub proof of concept
(`docs/work/PC-A-SIGNIN-report.md`, branch `p1/A-hub-poc`) found two gaps in today's admission behind one hub, now
D-046: every customer shares one connection key, so a group name alone (1) let a person of one customer into another
customer's entity when both had a group of the same name, and (2) gave a customer's group named like the staff's
group the platform role. No customer is behind a hub today. This change closes both before any customer goes there.

## What changed

**platform-identity-core** (`com.documentplatform.identity.admission`, additive):
- `HubOrganization` (alias exactly as the hub names it, customer `TEN-…`, kind `CUSTOMER` or `STAFF`) and
  `HubOrganizations` (the product's registry: `find(key, alias)`, `null` when unreadable).
- `CustomerEntities` (`entitiesOf(tenantId)`, `null` when unreadable).
- `CustomerFirstAdmission` over the existing pieces:
  - `organization(issuer, claim)`: the claim must be a list of exactly one non-blank name the registry knows
    (`ORGANIZATION_MISSING`, `ORGANIZATION_NOT_UNIQUE`, `ORGANIZATION_UNKNOWN`; registry unreadable →
    `POLICY_UNAVAILABLE`). A single string is refused: the hub sends a list.
  - `authorizedEntities(issuer, groups, claim)`: a CUSTOMER gets `EntityMembershipResolver`'s result cut to its own
    entities; STAFF gets none.
  - `platformRoles(issuer, groups, claim)`: STAFF only, from its own customer's platform grants, with the same role
    checks as `PlatformGroupAuthorization` (shared package-private helper `rolesFor`); a CUSTOMER gets none.
  - No refusal repeats the claim's value or a group name.
- `PlatformGroupGrants.activePlatformGrants(key, tenantId)`: one customer's platform grants. A default that refuses
  (`POLICY_UNAVAILABLE`), so an app's own store without it never merges customers.
- Three new `IdentityAdmissionException.Reason` constants with cause and fix texts; catalogue regenerated.
- `EntityMembershipResolver` and `PlatformGroupAuthorization` behave as before (the direct-OIDC path).

**platform-identity-jdbc:** schema V7 `V7__hub_organizations.sql`: `idn_hub_organization` (product, issuer, alias →
customer, kind; primary key per product, issuer and alias; at most one STAFF row per product and issuer; the customer
must exist). The app's user needs SELECT only (`IdentitySchema.SELECT_ONLY_TABLES`); set-up (sign-in step 2) will
write it. `IdentitySchema.VERSION` 7. `PostgresHubOrganizations`, `PostgresCustomerEntities`,
`PostgresIdentityLookup.activePlatformGrants(key, tenantId)`. SQL pinned in `ReleasedSqlFilesTest`.

**platform-identity-testkit:** `InMemoryIdentityStore.addHubOrganization` (same rules) and its lookup implements
`HubOrganizations`, `CustomerEntities` and the per-customer grants.

**Docs:** identity guide section 1 (table, file, grant), new section 9a, section 10 for app developers, the 1.4.0
upgrade note; the 1.4.0 release note; the CLAUDE.md identity rows.

## Decided differently from the posted shape

- `CustomerFirstAdmission` takes the stores and settings (as `EntityMembershipResolver` does) and builds the resolver
  itself, and its methods take the verified issuer (as the resolver's do) rather than a connection key.
- Unreadable staff platform grants refuse with `POLICY_UNAVAILABLE`; the direct path's `PlatformGroupAuthorization`
  keeps its `NO_ADMISSION_POLICY` for the same case (unchanged).

## Tests

Tests first: `de9b725` (it does not compile on its own commit: the new types did not exist yet; not run there).

- `CustomerFirstAdmissionTest` (9): the two findings, shown on today's admission and closed by the new one; entities
  within one customer stay separate; staff in no entity and platform roles from the staff grants only (and only
  those read); the organization claim (missing, empty, blank, a single string, a map, a number, two names, unknown,
  another case); no refusal repeats the claim or a group; unreadable registry, customer entities and staff grants;
  a store without per-customer grants refuses; the role checks kept.
- `InMemoryHubOrganizationsTest` (4) and `HubOrganizationsPostgresTest` (5, PostgreSQL test container): the registry
  per product and issuer, exact names, one row per alias, one staff organization, the customer must exist; customer
  entities; per-customer platform grants; customer-first admission over each store; the app's user needs SELECT only
  on the registry; unreadable tables give `null`.
- Version 7 in `IdentitySchemaTest`, `GrantHistoryTest`, `MachineBindingsTest` (upgrade runs to V7).

Runs (one JVM each, booked in MERGE-SLOT):
- identity-core 132, identity-testkit 40, identity-jdbc 81, all green (no test filter on these three);
- platform-setup 55, monitoring-testkit `BuiltInChecksTest` 11;
- catalogue: `CatalogueTest` 10, `PublicApiTest` 3, `ReleasedSqlFilesTest` 2 (V7 pinned);
- app check 26, of which `SetupJarTest.theReleasedJarShowsItsHelp` fails under `mvn test` because it needs the setup jar
  that only `mvn verify` packages (unrelated; CI runs `verify`);
- the product-name and neutral-word guards.

Found on the way:
- A `-Dtest='com.documentplatform.identity.**.*'` filter silently skipped some test classes, including the new
  ones, so the runs above use no filter or explicit class names.
- `InMemoryIdentityStore.Lookup` keeps its interfaces (`StableApiTest` counts a changed `implements` list as a
  change), so the registry and customer entities come from `hubOrganizations(product)` and `customerEntities()`.

