# PC-A-SIGNIN report: hub proof of concept (sign-in design note, step 1)

The sign-in design note (`docs/design/sign-in.md`, branch `p1/A-sign-in-design`) chose way A: SAML, LDAP / AD and
local accounts behind a login hub, so the app keeps seeing one OIDC issuer. Step 1 is the agreed hub proof of
concept: three made-up customers, eight checks. This report is its result. Steps 2 to 5 wait for it and the owner's
word.

## 1. What was set up

`HubProofOfConceptTest` in platform-identity-spring's tests. It runs only on request (`-Dplatform.hubpoc=true`),
takes about 25 s, and uses one throwaway Keycloak 26.8.2 test container. All names, passwords and keys are made up.

- **Realms** (`src/test/resources/hubpoc/`):
  - `hub`: the hub. Organizations are on, the web client is public with PKCE, there is a groups mapper
    (`full.path=false`) and an audience mapper, and two service accounts;
  - `c1-login`: stands in for customer 1's OIDC login system;
  - `c2-login`: stands in for customer 2's SAML login system (signed responses and assertions).
- **Hub set-up through the admin REST API**, as the set-up command would do it (`HubKeycloak`):
  - an OIDC identity provider for customer 1, with a claim-to-group mapper;
  - a SAML identity provider for customer 2, read from its metadata (signing certificate included), with
    attribute-to-group and profile mappers;
  - one Organization per customer, and `ops` for our staff;
  - e-mail-first routing set on each Organization's domain.
- **Customers:**

| Customer | Login | Entities | People |
|---|---|---|---|
| c1 | its own OIDC system | one | alice (`Supervisors`) |
| c2 | its own SAML system | A and B | dave (`Supervisors`), erin (A), gina (A and B) |
| c3 | accounts held in the hub | one | carol (`Reviewers`), carl (a group named `Platform-Operators`), olga |
| ops (our staff) | hub accounts with a one-time code | none | sam (`Platform-Operators`) |

- **The browser** (`HubBrowser`, `java.net.http`): code + PKCE, the e-mail page, the login pages, the SAML POST
  forms, back to the hub, then code for token. It keeps cookies per path, as a browser does: each realm sets its
  own `AUTH_SESSION_ID`.
- **The token path** is platform-core's own:
  - `NimbusJwtDecoder` on the hub's JWKS, with the issuer check and `RequiredAudienceValidator`;
  - `OidcJwtIdentityNormalizer`;
  - `EntityMembershipResolver` and `PlatformGroupAuthorization` over `InMemoryIdentityStore`: four customers, one
    ACTIVE connection each, all with the hub's one connection key;
  - `PushCaller` with a machine binding per entity.
- **Organization → customer:** a small registry map in the test, the prototype of design note item 4.

## 2. Results

| Check | Result |
|---|---|
| 1. Each customer's people land only in their own entities | **Pass**, with the Organization filter |
| 2. A customer 1 person is refused in customer 2, also with a same-named group | **Fails on today's admission (expected finding), passes with the Organization filter** |
| 3. In customer 2, a person of entity A cannot open B | **Pass** |
| 4. A person of both entities chooses and can switch | **Pass**: `selectOnlyIfUnambiguous` refuses, and `select` A and then B work with the same sign-in |
| 5. The two entities run different redaction rules | **The app's check.** platform-core's part passes: the two entities are told apart in every admission |
| 6. A service account for one entity cannot push into another | **Pass**: `PushCaller` gives the binding's own entity; a person's token is refused (`IDN_PUSH_NOT_MACHINE`) |
| 7. E-mail-first sign-in sends each person to the right login system | **Pass**: c1 → its OIDC login, c2 → its SAML login (response posted to the hub), c3 → the hub's own password page |
| 8. A staff sign-in reaches the platform screens, and no customer sign-in can | **Pass with the Organization filter**: sam gets `PLATFORM_OPERATOR` only with the one-time code; alice and carol get nothing. **Finding:** carl (customer 3) has a group named like the staff group and gets the platform role on today's check |

Probes:
- Customer 1's login system names someone with an e-mail of customer 2's domain. The hub refuses: "Email domain
  does not match any domain from the organization". No token.
- A hub account put into a second Organization. The hub asks the person to pick one ("Select an organization"), and
  the token names only the one picked. The picked customer's own grants still decide.
- A token without the Organization claim names no customer and is refused.

## 3. The shapes the design left open

- **Organization:** claim `organization`, a **list of strings holding the Organization aliases** (`["c2"]`). It is
  present only when the client asks for the `organization` scope (optional by default). It always holds exactly one
  entry, because the hub makes a person in several Organizations choose.
- **Groups:** claim `groups`, a list of strings with the group's own name (`full.path=false`). Groups set by the
  customer's login system come through the hub's mappers into hub groups, one subtree per customer (`/c1/…`).
- **Person token claims:** `acr, allowed-origins, aud (list), auth_time, azp, email, email_verified, exp,
  family_name, given_name, groups, iat, iss, jti, name, organization, preferred_username, realm_access,
  resource_access, scope, sid, sub, typ`.
- **Service account token claims:** `aud, azp, client_id, clientHost, clientAddress, exp, iat, iss, jti, scope,
  sub, typ`. No person claims, so `PushCaller` takes it as a machine.

## 4. What Keycloak Organizations did cleanly, and what not

**Cleanly:**
- e-mail-first routing to OIDC and to SAML;
- no review page on the first sign-in through a broker (`trustEmail`, complete profile);
- members added automatically on the first brokered sign-in;
- the Organization in the token;
- a person in two Organizations made to choose;
- another customer's domain refused;
- one-time codes accepted once: a second sign-in in the same 30 s window was refused ("Invalid authenticator
  code"). That is the one-use rule working; the test signs each person in once per run.

**Not cleanly, or not shown:**
- **Keycloak 26.8 moved the routing setting.** The domain names its identity provider and says `autoRedirect`; the
  older `kc.org.domain` / `kc.org.broker.redirect.mode.email-matches` keys on the provider do nothing. Set-up has
  to write the new form, and an upgrade of Keycloak can change it again.
- **Mandatory multi-factor for staff is not enforced by the Organization.** sam is asked for a code because he has
  one set up. Making it compulsory for the `ops` Organization needs a browser flow condition, or a required action
  on every staff account. This was not built. Staff stay in the hub realm, so there is no second issuer.
- **Groups are names only.** With `full.path=false`, two customers' `Supervisors` look the same in the token. That
  is the finding in checks 2 and 8, and why item 4 (the Organization filter) is needed.

## 5. What it means for steps 2–5 of the design note

- **Item 4 (customer-first admission) is required, not optional.** On today's admission, behind one hub issuer, a
  same-named group crosses customers (check 2), and a customer's group can carry the staff group's name to the
  platform role (check 8). The filter that closes both is small:
  - exactly one Organization in the token, known to the product's registry;
  - entities of that customer only;
  - platform roles only for the staff Organization.
- **Hub mode in setup (item 2) writes:**
  - the identity provider and its mappers;
  - the Organization with its domains, the domain's `identityProviderAlias` and `autoRedirect`;
  - members for hub accounts;
  - the `organization` scope on the web client (as a default scope, so it cannot be left out);
  - for staff, the one-time-code flow condition.
- **The test sign-in for SAML (item 3):** reading the customer's metadata with `import-config` already gives the
  signing certificate and the addresses to check. LDAP was not part of this proof; it needs its own test against a
  directory (an LDAP test container).
- **Local accounts (item 5):** hub accounts with their Organization membership behave like brokered people in the
  token.

## 6. Not done here

- No LDAP / AD directory: this proof covered OIDC, SAML and hub accounts, as §13 asks.
- No production code, schema or library. The test uses only the existing test dependencies (Testcontainers,
  Spring Security, Nimbus).
