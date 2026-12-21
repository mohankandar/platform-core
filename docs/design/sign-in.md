# Native sign-in: OIDC, SAML 2.0, LDAP / Active Directory and local accounts in the app

**Status: PROPOSAL, revision 4. The owner's approval is needed; nothing is implemented before his yes.**
Owner of the work: session A. Written 2026-12-20 / 21.

## Revision history

- **Revision 1 (2026-12-20, `b82c70b`)** recommended a login hub (Keycloak). Its proof of concept
  (`p1/A-hub-poc`, report `docs/work/PC-A-SIGNIN-report.md`) worked and found the tenant-isolation defect **D-046**:
  when two customers' login connections share one key (provider ID, issuer, API audience), one customer's people reach
  the other's entities and staff role.
- **Owner, 21:14:** no extra mandatory infrastructure. **Authentication is native in the app; the hub is not used.**
- **Revision 2 (`2c30e69`)** proposed an embedded Spring Security Authorization Server issuing the app's own tokens,
  with a backend-for-frontend session as a later step.
- **Owner, 22:07:** platform-core 1.4.0 withdrawn (D-046 released unfixed); the fix comes in 1.4.1.
- **Owner, 22:37 and 22:39 (this revision):**
  - server-side sessions with Spring Security are evaluated as the **preferred browser mechanism**. If they meet the
    needs, there is no embedded authorisation server only to make tokens for our own frontend;
  - machine and external API authentication is a **separate section**;
  - new sections on role separation and vendor support access, and on the sign-in audit (D-048);
  - the estimate broken down by component, with what is reused, what is mandatory or optional, the phases, and person
    and elapsed days;
  - we build enterprise authentication integration, **not an identity product**: anything that serves only an identity
    product is cut.
- **Owner, 2026-12-21 00:32 (D-053):** permanent group IDs are mandatory; no group name grants anything
  (section 14).
- **Owner, 2026-12-21 01:36 (pre-production rule):** no production installations, so every compatibility layer,
  migration path and fallback that served only earlier versions is removed (sections 18 and 25 list what and how much).
- **Revision 4 (2026-12-21, design chat 08:00):** session E's independent security read of revision 3 (`74e618d`:
  16 MUST, 16 SHOULD, none changing the architecture) is folded in, every item. Where each one is answered:
  section 23's last table. Also: LDAP DNs and SAML values shaped like paths count as names (section 14, pending
  owner question 12). Estimates revised in section 25.
- **Owner, 2026-12-21 09:12:** server-side sessions approved in principle; implementation not authorised. The
  estimates are reconciled into one authoritative set (section 25; section 4 still said 57–85, and the brief quoted
  revision 3's 82–125), and section 27 adds the delivery proposal: milestones, real session capacity, elapsed days and
  the minimum for the first commercial customer.
- **Owner, 2026-12-21 09:45:** architecture approved; the full 95–142 and any implementation are not. Section 28 is the
  minimum on-premises OIDC release (R1): vendor support access and the hosted service deferred and disabled,
  privileged-user safeguards against late group removal, the nine time-boxed proofs. The owner's answers are recorded
  in section 26.

## Contents

1. Decision and scope
2. What stays frozen, and what changes
3. The shape: the app signs people in on the server, the browser holds a session cookie
4. **The main question: server-side sessions or an embedded authorisation server, point by point**
5. The provider interface
6. Compatibility: Java 21, Spring Boot 4.2, Spring Security 7, Spring Session
7. The browser session: cookie, CSRF, fixation, expiry, revocation, several instances
8. Logout, and the customer's own login system
9. **Machine and external API authentication** (separate from the browser)
10. OIDC to Microsoft Entra ID, Okta and others: Authorization Code + PKCE on the server
11. SAML 2.0
12. LDAP / Active Directory
13. Local accounts: passwords, multi-factor, recovery, the emergency administrator
14. **Role separation and vendor support access**
15. **The sign-in audit (D-048)**
16. Tenant isolation at every layer, and role changes during a live session
17. Keys and secrets that remain
18. Replacing today's sign-in, and rollback
19. Licences, vulnerability scanning, supply chain
20. Automated tests: integration, regression, negative security tests
21. Disconnected (air-gapped) installations
22. The owner's constraints
23. Threat model
24. What goes in platform-core and what in the app
25. **Estimates**: by component, reuse, mandatory and optional, phases, person and elapsed days
26. Questions
27. **Delivery proposal**: milestones, prerequisites, capacity, elapsed time, the first customer
28. **The minimum on-premises OIDC release (R1)**, owner 2026-12-21 09:45: scope, reuse, privileged users, proofs

Facts marked **(verified)** were read on 2026-12-20 from the libraries' own POMs or jars, or from the code (platform-core
`next`, the first app's `next`). **(not verified)** marks what still needs checking. Versions: Spring Boot 4.2.0's BOM
was read locally; revision 2 read 4.2.1's from Central (Spring Security 7.2.1, Spring Session 4.2.0).

## 1. Decision and scope

Fixed by the owner (21:14, 22:39) and taken as given here:

1. **The app signs people in itself, on the server,** through OIDC, SAML 2.0, LDAP / AD or a local account, behind
   **one provider interface**.
2. **The browser holds only an `HttpOnly` session cookie.** No token reaches the browser.
3. **No embedded authorisation server** only to make tokens for our own frontend (section 4 shows sessions meet the
   needs).
4. **Spring Security SAML with OpenSAML 5**, from a restricted repository admitting only `org.opensaml` and
   `net.shibboleth`.
5. **Local accounts in the app's existing database.** Sessions in the existing database too.
6. **Per-customer sign-in configuration in the IT Admin screen.**
7. **Machines and external APIs keep bearer tokens** on their own routes (section 9), never the browser mechanism.
8. External identity hubs only as an optional future integration (one more OIDC or SAML provider).

**Cut, because only an identity product needs it:**

- issuing tokens for other applications;
- an OAuth 2.0 / OIDC provider endpoint, dynamic client registration, consent screens;
- the app's own token signing keys and JWKS;
- refresh-token rotation and reuse detection;
- token revocation and introspection endpoints;
- user self-registration;
- social login;
- a user directory for other systems;
- SCIM provisioning;
- passkeys, which stay optional (section 25).

What a signed-in person may do (roles, permissions, document rules, workflows) stays in the app (section 22).

## 2. What stays frozen, and what changes

**Frozen today** (the app's own rules), "Enterprise Identity R1 and OIDC session continuity", has two parts:

- **The browser:** Authorization Code + PKCE in `auth.ts`.
  - The access, ID and refresh tokens, state and verifier are in `sessionStorage` (the app's own `*.oidc.*` keys; verified).
  - Refresh happens before expiry, and a refused refresh fails closed.
  - Sign-out clears everything.
- **The API:** a stateless JWT resource server, deny by default. The first app's `SecurityConfig` builds:
  - `NimbusJwtDecoder.withIssuerLocation(issuer)` with a key cache;
  - platform-core's `RequiredAudienceValidator`;
  - `SessionCreationPolicy.STATELESS`, `oauth2ResourceServer().jwt()` and `anyRequest().authenticated()`;
  - CORS allowing `Authorization`, `Content-Type`, `X-Correlation-Id` and `X-Selected-Tenant-Id` (all verified).
- The IT tenant owns the sign-in configuration (`TENANT_AUTH_MANAGE`). A connection is activated only after a fresh,
  passing test of that exact version.
- The role and tenant boundary.

**Approved changes** (owner 21:11):

- the IT Admin screen;
- test sign-in in general;
- tenant identity enforcement (one login connection, one customer; D-046).

**What this proposal changes, each needing the owner's yes:**

| Change | Frozen part touched |
|---|---|
| The browser signs in through the app (a redirect to `/login`), not at the customer's system directly; `auth.ts` loses token handling, refresh and storage; API calls carry the cookie and a CSRF header | the browser flow |
| The browser routes of the API accept the session, not a bearer token; the machine routes keep the bearer chain unchanged | the API chain, split in two (section 9) |
| The customer's IT registers the app once as a confidential web client at its own system (section 18) | the customer's set-up, once |

**Kept, in the new form:**

- deny by default;
- the chosen entity re-checked on every request;
- the role boundary;
- fail closed when the sign-in can't be confirmed;
- a full sign-out;
- PKCE, now between the app and the customer's system.

## 3. The shape: the app signs people in on the server, the browser holds a session cookie

```
 browser ──(1) GET /login (which customer?) ───────────►  the app (one process, one origin behind nginx)
                                                          ├─ Provider: OIDC client | SAML SP | LDAP bind | local account
 customer's IdP ◄──(2) OIDC / SAML redirect (server) ───  │    → AuthenticatedIdentity (platform-core, unchanged type)
 LDAP server    ◄──     LDAP bind (server side) ───────   ├─ Customer + entity admission (platform-core admission)
                                                          ├─ Session: Spring Session JDBC in the app's database
 browser ◄──(3) Set-Cookie __Host-session (HttpOnly) ───  │
 browser ──(4) /api/** with the cookie + CSRF header ──►  ├─ Browser chain: session, CSRF, deny by default
 machines ──(5) /api/v1/external-intakes … bearer ─────►  └─ Machine chain: today's JWT resource server, PushCaller
```

- **One origin.** The app's cluster install serves the UI at `/` and the API at `/api/` through one nginx (verified,
  the app's cluster nginx configuration), so the cookie needs no cross-site rules.
- **Which customer** (step 1): on premises there is one customer, so the step is skipped. On the hosted service it
  comes from the address or a sign-in name (question 2). It only chooses the provider; **admission never trusts it**
  (section 16).
- **The session** holds the result of the sign-in:
  - the stable person ID;
  - the customer (tenant ID) taken from the connection;
  - the connection;
  - the provider type;
  - the groups as the provider gave them (by immutable ID, section 14);
  - the MFA facts and the sign-in time.

  Entity and role admission run on it per request, as today.

## 4. The main question: server-side sessions or an embedded authorisation server, point by point

| Point | Server-side sessions (recommended) | Embedded authorisation server (revision 2) |
|---|---|---|
| **Existing REST API consumers and integrations** | Unchanged. Push-API intake and the scan bridge keep their bearer tokens from the customer's system on their own routes (section 9). Outbound integrations are not sign-in at all | Unchanged in the same way; client credentials from the app's server were only an option |
| **Browser vs non-browser needs** | Two chains, split by route: the browser chain only takes the session, the machine chain only takes bearer tokens. A person's token is refused on machine routes (today's `IDN_PUSH_NOT_MACHINE`) | One token type for both, which is what an authorisation server is for; we don't need that, because machines already have their own path |
| **Microsoft Entra ID / Okta** | The app is a confidential OIDC client (Authorization Code + PKCE + `nonce`), the most common enterprise registration ("Web" platform). Groups as today | The same upstream registration: the app's server is also a confidential client of Entra / Okta |
| **HttpOnly, SameSite, CSRF** | `__Host-` cookie, `HttpOnly`, `Secure`, `SameSite=Lax` (section 7). CSRF token on every state-changing call (Spring Security 7's `csrf().spa()`, verified in the 7.2.0 jar), plus an `Origin` check. No token can be read by script | Tokens in `sessionStorage`, readable by any script on the page (an XSS bug carries them away). Cookies only with the later BFF step |
| **Session fixation** | Spring Security changes the session ID at sign-in by default (`ChangeSessionIdAuthenticationStrategy`, verified in the 7.2.0 jar); kept on, with a test | Not applicable in the browser; the server's own login session has the same rule |
| **Expiry** | Idle 30 minutes and absolute 8 hours (customer settings within platform limits). Idle is Spring Session's; absolute is added by platform-core (the sign-in time is in the session and checked per request) | 5-minute access tokens, rotated refresh tokens with platform-added reuse detection, idle and absolute limits on the refresh chain |
| **Revocation** | Delete the session rows: by person, by connection, by customer. It takes effect at the **next request**, on every instance | `not_before` per person checked from a short cache (≤ 30 s), plus refresh-token revocation |
| **Several instances; where sessions live** | **Existing database only:** Spring Session JDBC (`spring-boot-starter-session-jdbc`, managed by Boot 4.2: Spring Session 4.2.0, Apache-2.0, verified in the BOM and `spring-session-bom`'s POM). No sticky routing. Tables made by the identity schema step, never by Boot (`initialize-schema=never`), DML-only user. Cost: one read, and usually one write, of a small row per request (not measured; section 20 measures it) | Stateless API; the server's authorisation, session and key tables in the same database |
| **Tenant isolation, role changes in a live session** | The customer is fixed in the session from the connection; every request re-checks the entity and reads grants as today, so a grant change counts at the next request. Group changes made in the customer's system count at the next sign-in (≤ 8 h), or at once when IT signs the person out (section 16) | The same, with the `tid` claim; group changes count at the next refresh |
| **Logout and the upstream IdP** | Session deleted, cookie cleared (`Clear-Site-Data`), then OIDC RP-initiated logout or SAML single logout. OIDC back-channel logout lets the customer's system end our sessions (Spring Security 7 has it: `OidcBackChannelLogout*`, verified in the 7.2.0 jar) | The same, plus revoking our refresh token |
| **Migration and rollback** | None needed (owner 01:36: no production installations). The release replaces today's sign-in; rollback is the previous release with its database backup (section 18) | The same under the rule: only the issuer changes |
| **Frozen scope** | Changes the browser flow (`auth.ts`): it becomes smaller, not larger | Keeps the browser flow, but adds a token issuer the app must then run for ever |
| **What we must build and keep** | Session wiring and two chains; no keys, no JWKS, no token store | Authorization Server wiring, a hashed authorisation store, refresh-token reuse detection, signing keys in Vault with rotation and withdrawal drills, a JWKS, then a BFF anyway for cookies |
| **Security** | No token in the browser. A database copy holds live session IDs until they expire (section 7: stored as hashes where Spring Session allows, else the DML-only user and short idle time) | Tokens in the browser until the BFF step; a stolen signing key forges any token |
| **Effort, implementation** | **68–99 person-days** (section 25, the authoritative numbers) | about **69–100** without cookies, **75–110** with the BFF step that sessions give from the start |
| **Effort, hardening** | **27–43** | about **30–48** (key rotation and withdrawal drills, token attacks) |
| **Upkeep** | Spring Session's tables and one setting; no key ceremonies | Signing keys, JWKS rotation, the authorisation server's upgrades and advisories |

**Recommendation: server-side sessions.**

- They meet every browser need.
- They remove the main browser risk (token theft by script).
- They cut the token-issuing machinery that only an identity product needs.
- Machines are unaffected.

The embedded server would only pay off if other applications had to trust tokens from the app. Nobody has asked for
that.

## 5. The provider interface

One small interface in platform-core (package `com.documentplatform.identity.login`, section 24). The browser chain's
login step calls it.

```java
public interface SignInProvider {
    ProviderType type();                                   // OIDC, SAML, LDAP_AD, LOCAL
    /** Starts a sign-in: a redirect to the customer's system (OIDC, SAML) or a form (LDAP, local). */
    SignInStep start(LoginConnection connection, SignInRequest request);
    /** Finishes it: the IdP's answer, or the form's user name and password. */
    SignInOutcome finish(LoginConnection connection, SignInAnswer answer);
}
// SignInOutcome = Signed(AuthenticatedIdentity, SignInFacts{amr, mfaDone, authTime}) | Refused(PlatformCode)
```

- **The connection** is today's `idn_login_connection` row, extended per type. `provider_type` already allows `OIDC`,
  `SAML` and `LDAP_AD`; `LOCAL` is added.
- **Admission** runs on `AuthenticatedIdentity`, today's type, the same for every provider: `EntityMembershipResolver`,
  `PlatformGroupAuthorization` and D-046's one-customer rule.
- **The stable person ID** is `(connection ID, provider subject)`:
  - OIDC `sub`;
  - a persistent SAML `NameID` or a configured attribute;
  - LDAP `objectGUID` / `entryUUID`;
  - the local account ID.

  Never the e-mail address, which changes and can be reused.

  **The connection ID is stable** (E D3). Replacing a connection through today's draft → test → activate flow keeps
  the same connection ID; only the connection's version moves. So "person disabled in the app", per-person locks and
  the audit's continuity survive a replacement, and a disabled person cannot sign in again after IT replaces the
  connection. Test: disable a person, replace the connection, the person is still refused. Changing the provider's
  key (issuer, entity ID, LDAP URL) is a new connection, not a replacement: its people are new person IDs with no
  grants and no carried-over state until IT maps their groups there.
- **Every refusal is a `PlatformCode`** (`IDN_LOGIN_*`). The text never names the person, the group or the password.

## 6. Compatibility: Java 21, Spring Boot 4.2, Spring Security 7, Spring Session

| Piece | Managed by Spring Boot 4.2 | Notes |
|---|---|---|
| Spring Security | 7.2.x (verified, BOM) | as today; `oauth2Login`, `saml2Login`, form login, `csrf().spa()`, back-channel logout all in it (verified, 7.2.0 jar) |
| Spring Session | 4.2.0, `spring-boot-starter-session-jdbc` / `spring-boot-session-jdbc` (verified, BOM) | Apache-2.0 (verified, POM) |
| OIDC client | `spring-security-oauth2-client`, starter `spring-boot-starter-security-oauth2-client` (verified, BOM) | registrations read from the database, not properties |
| SAML service provider | `spring-security-saml2-service-provider`, starter `spring-boot-starter-security-saml2` (verified, BOM) | needs **OpenSAML 5.2.3** (verified, revision 2), not on Maven Central (section 19) |
| LDAP | `spring-security-ldap`, Spring LDAP 4.2.0, UnboundID 7.0.6 in 4.2.0's BOM (verified) | question 3 |
| Java | 21 | as today |

**No framework upgrade.** Everything is in the Boot 4.2 line the platform already uses. The only new repository is
OpenSAML's.

## 7. The browser session: cookie, CSRF, fixation, expiry, revocation, several instances

- **Cookie:** `__Host-session`, `Secure`, `HttpOnly`, `Path=/`, no `Domain`. The value is a random session ID from
  Spring Session.
- **SameSite: `Lax`**, not `Strict`:
  - The return from the customer's OIDC system is a top-level GET from another site. With `Strict`, the browser would
    not send the cookie there, and the `state` / `nonce` check would fail.
  - Because of that, OIDC uses `response_mode=query`, never `form_post`.
  - **The SAML return is a cross-site POST, which carries no `Lax` cookie either.** The SAML request store is
    therefore in the database, keyed by the request ID (section 11), not in the session. The session is made only
    after the assertion has been checked.
  - **The SAML return is still bound to the browser that started it** (E D4, login CSRF): starting a SAML sign-in
    sets a short-lived pre-login cookie `__Host-saml-pre` (`Secure`, `HttpOnly`, `SameSite=None`, 10 minutes, a
    random value), and the stored request carries its hash. A response whose browser does not present the matching
    cookie is refused (`IDN_LOGIN_SAML_NOT_THIS_BROWSER`). The cookie and its stored hash are single-use: both are
    cleared when the response is handled, accepted or refused. So an insider cannot post their own valid response
    into a colleague's browser and have the colleague work in the insider's account.
- **CSRF:**
  - Spring Security's CSRF token on every state-changing call, in a header the SPA sends.
  - **The token is kept in the session, not in a script-readable cookie** (E D5): the SPA gets it from
    `/api/session`, so a sibling subdomain (question 2) cannot plant it. `csrf().spa()`'s `XSRF-TOKEN` cookie
    (double-submit, no `__Host-` prefix) is not used.
  - `SameSite=Lax` already keeps the cookie off cross-site POSTs.
  - The `Origin` header must be the app's own on state-changing calls; when it is missing, `Referer` must be. **A
    state-changing call with neither is refused** (E D6), not passed.
  - GET calls change nothing (a rule the app already follows; checked by test).
- **Fixation:** a new session ID at sign-in (Spring Security's default, kept). The pre-login session holds nothing but
  the OIDC request. **The session ID is also renewed whenever a person's powers rise inside a live session** (E A7):
  an MFA step-up, a support window opening for them, the emergency administrator's use. **The CSRF token kept in the
  session is renewed together with it** (Spring renews it only at sign-in), and the SPA reads the new one from
  `/api/session`.
- **Pre-login sessions** (anonymous `/login` hits, E D7) live 10 minutes, are rate-limited per source address, and are
  purged on their own schedule, so a flood of `/login` requests cannot grow the session table.
- **Expiry:**
  - Idle: 30 minutes, which is Spring Session's `maxInactiveInterval`.
  - Absolute: 8 hours, added by platform-core: the sign-in time is a session attribute, checked on every request, and
    the session is deleted when it is older.
  - The customer sets both within platform limits (idle 5–60 minutes, absolute 1–12 hours).
  - The SPA learns the remaining time from `/api/session` and warns before the idle end.
  - **Polling never keeps a session alive** (E D1). Spring Session moves the last-access time on every request, so
    platform-core keeps its own "last person action" time in the session and ends the session on it. `/api/session`
    and the app's declared background calls (notifications, job status) do not move it. Test: polling only, no person
    action, signed out at the idle limit.
- **Validity on every request** (E D2): from a short cache cleared on change, every request checks that the session's
  connection is ACTIVE, its customer is not suspended, the person is not disabled and the entity slot is still
  licensed. A failing check deletes the session and refuses (`IDN_LOGIN_SESSION_NO_LONGER_VALID`). This is the wall.
- **Revocation** is the clean-up behind that check: "sign this person out", "disable account", a connection
  deactivated and a customer suspended each delete the matching rows. Spring Session JDBC indexes only the principal
  name (not verified for 4.2.0), so platform-core keeps its own index rows (session → connection, customer, person) in
  the same tables' transaction.
- **Several instances:** Spring Session JDBC in the existing PostgreSQL, so no sticky routing.
  - The tables are made by the identity schema step under the identity history table, never by Boot. The runtime user
    may only read and write rows.
  - Expired rows are purged on a schedule, with one instance at a time (a lock).
- **What a session row holds:** only the platform's own small principal type and the sign-in facts. Never a password,
  an upstream token in clear, or an assertion.
  - Attributes are written as JSON, not Java serialisation, so the database never feeds Java deserialisation (Spring
    Session takes a converter; JSON for the JDBC version is not verified).
  - An upstream refresh token, kept only if question 8 is yes, is sealed with `ValueCipher`.
- **Session IDs in the database:** Spring Session JDBC stores the session ID as it is (not verified against 4.2.0's
  schema). Someone who can read the table could ride a live session until its idle end. **Proposal:** a small
  repository wrapper in platform-core that stores and looks up the SHA-256 of the ID. Until it is proven feasible
  (phase 1, first step), the controls are the DML-only user, no read access for support roles and the short idle time.
- **Headers on every page:** `Cache-Control: no-store` on API answers, a strict `Content-Security-Policy` (the app's
  web scan already checks it), `Referrer-Policy: no-referrer`.

## 8. Logout, and the customer's own login system

- **Sign-out:**
  1. `POST /logout` with the CSRF token.
  2. The session row is deleted and the cookie cleared; `Clear-Site-Data: "cache", "cookies", "storage"`.
  3. Then the person is sent on to the customer's system: OIDC RP-initiated logout, or SAML single logout when the IdP
     supports it (`Saml2LogoutConfigurer`, verified). The `id_token_hint` for RP-initiated logout is kept in the
     session **sealed with `ValueCipher`** (E D8), like every upstream token: never in clear in the session row.
  4. LDAP and local accounts end in the app.
- **Back-channel logout:** when the customer's OIDC system supports it (Okta and Entra differ; not verified per
  system), its logout token ends the matching sessions here (`OidcBackChannelLogoutFilter`, verified in the 7.2.0 jar).
  The token is checked like an ID token: signature, issuer, audience and `events`. **It is scoped to its connection**
  (E C3): a logout token from connection X ends only X's sessions, found by `(connection, sub)` or `(connection, sid)`,
  never by `sub` alone. Its `jti` is kept until its expiry, and a repeat is refused (as the SAML replay cache).
- **The customer's session can outlive ours, and the reverse.** A sign-in that finds the customer's session still
  alive needs no password again. That is the customer's policy, not ours. A customer can force a fresh password with
  `prompt=login` / `ForceAuthn` per connection.

## 9. Machine and external API authentication (separate from the browser)

**Today** (verified, the app's `next`):

- **Push-API intake** (`/api/v1/external-intakes`) and the **scan bridge** (`/api/v1/scanner-intakes`, with
  `BridgeSignIn`) call the API with a bearer token from the customer's system (client credentials), on their own nginx
  location.
- The client ID is bound to an entity and source (`PostgresMachineEntityBindings`, `PushCaller`). A person's token is
  refused (`machineUserClaims`, `IDN_PUSH_NOT_MACHINE`). A client certificate may be required.
- **Outbound integrations** (polling, export, callbacks) are the app calling others, through `platform-outbound` with
  their own sign-in bundle. They are not sign-in to the app.

**In this design:**

- **The machine chain stays as it is:** a stateless JWT resource server trusting the customer's issuer and audience,
  `PushCaller`, bindings, certificate checks. It matches only the machine routes (`securityMatcher`), has no session
  and no CSRF, and refuses a cookie.
- **The browser chain** matches every other `/api/**` route, takes the session only, and refuses a bearer token there
  (`IDN_LOGIN_BEARER_ON_BROWSER_ROUTE`).
  - That also catches a person trying to script the browser API with a token.
  - If a customer needs a person-level API (not asked today; not verified that nobody uses one), it gets its own
    routes on the machine chain, never a mixed chain.
- **A person's token never passes the machine chain** (E F1). The machine chain trusts the same customer issuer as
  the new confidential web client, so:
  - it accepts only the machine API audience, and that audience may never equal a connection's web client ID
    (checked when a connection is activated, `IDN_LOGIN_AUDIENCE_IS_WEB_CLIENT`);
  - it refuses ID tokens: a token with `nonce`, or one whose `typ` is not `at+jwt` where the issuer marks access
    tokens;
  - `IDN_PUSH_NOT_MACHINE` (configured claims) stays, as the second wall.
- **A third chain for the public sign-in routes** (E F2): `/login`, `/login/oauth2/code/*`, `/saml2/**`, `/logout`,
  the static files and the health endpoint each sit on an explicit, named chain. Every other path is denied, the
  actuator included.
- **Route lists are code in the app**, with a test that every controller sits on exactly one chain, and that every
  path on no list is denied.
- **D-046 for machines:** the bindings are per customer and product. The same one-key-one-customer rule applies to
  the issuer and audience the machine chain trusts, and C's 1.4.1 fix covers `MachineEntityBindings` through the
  lookups.
- **Later, optional:** none needed. Machines never use the browser mechanism.

## 10. OIDC to Microsoft Entra ID, Okta and others: Authorization Code + PKCE on the server

- **The client:** `oauth2Login` with a `ClientRegistrationRepository` over `idn_login_connection`. That gives one
  registration per connection, read when used and dropped from a short cache when the connection changes.
- **The flow:** Authorization Code with PKCE (S256) **and** `nonce`, and `state` in the pre-login session.
  - The redirect URI is exact: `https://<app>/login/oauth2/code/<connection>`.
  - The ID token's signature is checked from the customer's JWKS, fetched through `platform.outbound.*` as the test
    sign-in does. Issuer, audience, expiry and `nonce` are checked, with 60 s of clock skew.
  - **The callback stays on the connection that started it** (E C2, IdP mix-up): the `<connection>` in the callback
    path must be the connection stored with `state` in the pre-login session, else the callback is refused. When the
    customer's system returns `iss` (RFC 9207), it must equal that connection's issuer.
- **Client authentication:** a client secret by secret reference (`SecretResolver`, never logged), or `private_key_jwt`
  with a key kept like the integrations' client certificates (sealed with `ValueCipher`, `IntegrationCredentials`'
  CURRENT / NEXT pattern). Entra prefers certificates; Okta takes both (not verified per tenant setting).
- **Groups:** from the ID token or userinfo claim configured per connection, as immutable IDs (section 14).
  - **Entra** emits group object IDs by default (Microsoft's documentation; not verified on a tenant here). More than
    200 groups gives an overage link instead. **Owner 09:45 (question 4): application-assigned groups first**, so the
    token carries only the groups assigned to the app; nested-group limits are written down in the install guide. **A
    token with the overage link and no groups counts as no groups** (E B4), with its own code in the audit
    (`IDN_LOGIN_GROUPS_OVERAGE`); nothing else is tried.
  - **Okta's** default `groups` claim gives names (not verified). An Okta connection must still deliver permanent
    group IDs (section 14): through a claim that carries the IDs, or by reading the person's group IDs from Okta's API
    at sign-in. **Owner 09:45 (question 5): proven on an authorised developer tenant before any API dependency**
    (proof 7, section 28.6).
- **Discovery and checks before activation:** today's `OidcTestSignIn`, unchanged.

## 11. SAML 2.0

- **Library:** `spring-security-saml2-service-provider` with OpenSAML 5.2.3 (`OpenSaml5AuthenticationProvider`;
  verified, revision 2).
- **SP-initiated only.** IdP-initiated sign-in is off: it cannot be tied to a request, and it is the classic replay
  and injection route.
- **What is checked** (by the library unless marked):
  - **Signatures:** we require the **assertion** signed, or the response signed with the assertion inside it, by a
    certificate from the IdP's current metadata.
  - **Algorithm allow-list:** RSA-SHA256 or better, ECDSA-SHA256 or better. SHA-1 is refused. Platform-core adds the
    allow-list (the library's default list is not verified).
  - **Statements:** issuer, audience, recipient and destination, `NotBefore` / `NotOnOrAfter`, within 60 s of clock
    skew.
  - **SP entity ID and ACS address per connection** (E C1): `https://<app>/saml2/<connection>` and
    `https://<app>/login/saml2/sso/<connection>` (one `RelyingPartyRegistration` per connection). An assertion is
    accepted only when its audience and destination are that connection's own, and that connection is the one stored
    with the `InResponseTo` request. So an assertion an IdP issued for one customer's connection is refused at every
    other connection that trusts the same IdP certificate.
  - **`InResponseTo`** against the stored request. **The request store is in the database** (Spring's
    `Saml2AuthenticationRequestRepository` is pluggable). Two reasons: the cross-site POST back carries no
    `SameSite=Lax` cookie, and several instances must share it.
  - **Replay:** Spring Security has **no assertion-ID replay cache** (verified, revision 2), so platform-core adds one.
    Each assertion ID is stored until its `NotOnOrAfter`, with a unique index shared by every instance.
  - **XML:** OpenSAML's hardened parser pool (no DTDs, no external entities), and a size limit before parsing.
  - **Encrypted assertions** are supported. A customer may require them.
- **Certificate rotation:**
  - The IdP's metadata is fetched on a schedule (its signature checked against a pinned certificate when signed), or
    uploaded by IT.
  - During a rotation, both certificates are accepted until the metadata drops the old one.
  - Our SP keys (section 17) rotate the same way.
  - Expiry warnings at 30, 7 and 1 days through platform-monitoring.
- **Attributes:** the person ID from a persistent `NameID` or a configured attribute; groups from a configured
  attribute that carries permanent group IDs (AD FS: the group SID). **A SAML connection whose group attribute does
  not carry the declared ID form cannot be activated** (E B2); there is no name fallback (section 14). A mutable SAML
  group path is never a permanent ID (owner 09:45).
- **Test sign-in:** D's `SamlTestSignIn` (PR #133).

## 12. LDAP / Active Directory

- **Connection:**
  - `ldaps://`, or `ldap://` with StartTLS. A plain connection only on this machine under a development licence, as
    for issuers today.
  - The certificate's host name is always checked, and never switched off.
  - Trust is the system store plus `platform.outbound.private-ca-file`.
  - Connect and read timeouts; no referrals followed; a pool that works with TLS too (question 3).
- **Sign-in: search, then bind.**
  - A service account finds exactly one entry by the configured filter: its DN, plus a password by secret reference,
    never logged. None or several entries refuse.
  - Then the app binds as that entry's DN with the person's password.
  - **Empty passwords are refused before any call:** a bind with a DN and an empty password is an unauthenticated
    bind, which many servers accept.
- **Injection:** the user name is escaped for filters (RFC 4515) and DNs (RFC 4514), with Spring LDAP's `LdapEncoder`
  or UnboundID's encoders. Filters come only from the connection's template, with one placeholder.
- **Groups** (E B3: `memberOf` and the nested-group rule return **DNs**, and a DN is a renamable name):
  - The group DNs come from AD `memberOf` or a group search; nested groups only when configured
    (`1.2.840.113556.1.4.1941`).
  - Each DN is then resolved, by a search at sign-in under the service account, to the group's `objectGUID` (or
    `objectSid` for AD, `entryUUID` for other directories), in one search for all of the person's groups.
  - A DN that cannot be resolved grants nothing. A DN is never stored, granted or matched.
- **The person ID** is `objectGUID` or `entryUUID`, never the DN.
- **The password in memory** lives only for the bind, in a `char[]` cleared afterwards. It is never in a log,
  exception, `toString` or session.
- **Test sign-in:** D's `LdapTestSignIn` (PR #133).

## 13. Local accounts: passwords, multi-factor, recovery, the emergency administrator

Kept to what enterprise installations need: customers without a usable directory, and the emergency administrator.

- **Where:** `idn_local_account` in the app's database, per customer.
- **Passwords:**
  - **Argon2id**, m = 19 MiB, t = 2, p = 1 (OWASP), through Spring Security's `Argon2PasswordEncoder` with Bouncy
    Castle (`bcprov-jdk18on`, MIT; already used by platform-integration-sftp).
  - A FIPS installation uses PBKDF2-HMAC-SHA256 with 600,000 iterations instead.
  - A hash is redone at the next sign-in when the parameters change.
- **Policy (NIST SP 800-63B-4, July 2025):**
  - At least 15 characters as the only factor, at least 8 with a second factor; at least 64 allowed.
  - No composition rules, no periodic change.
  - A blocklist of common and breached passwords, shipped as a file.
  - At most 100 consecutive failures before a lock-out, with growing delays, counted per account and per address.
- **Multi-factor:**
  - **TOTP** (RFC 6238, on `javax.crypto.Mac`; the secret sealed with `ValueCipher`). Each code is accepted once,
    and attempts are rate-limited.
  - Required per customer policy, always for the emergency administrator and vendor support (section 14).
  - The customer's own systems report their MFA (`amr` / `acr`, `AuthnContextClassRef`). A customer may require it
    there too.
  - Passkeys are optional (section 25).
- **Recovery:**
  - A one-time e-mail link (platform-notifications), valid 30 minutes, used once, stored hashed. With MFA, the second
    factor or one of ten single-use recovery codes is needed as well.
  - An administrator reset sends a link. A temporary password is only for a person without e-mail: shown once, and
    changed at the next sign-in.
  - Recovery never says whether an account exists.
- **Emergency administrator (on premises):**
  - **Off by default.**
  - Switched on only at the server (`<app> emergency-admin enable --for 2h`), which prints a set-up link valid for 15
    minutes. That makes it the customer's own break-glass, on their machine.
  - MFA on first use; it switches itself off when the time ends.
  - Every enable, sign-in and action is audited (section 15) and alerted.
  - It holds customer-level admin roles only: never vendor roles, and never an entity's documents unless granted for
    that session. **That grant needs a second person** (E A6): the entity's own business admin, or a second customer
    IT admin, never the person who enabled the emergency administrator.

## 14. Role separation and vendor support access

**Three kinds of role, kept apart in the role catalogue** (`EntityRoleCatalog` gains a kind per role):

| Kind | Who holds it | Granted by | Never |
|---|---|---|---|
| **Entity roles** (the app's, per entity: reviewer, approver, …) | the customer's people | the customer's IT, on the IT Admin screen or by the setup file | across customers |
| **Customer admin roles** (customer-level: IT administration of sign-in, entities, settings; P028's platform-wide grants, `entity_id` `*`) | the customer's IT people | the customer's IT and the setup file | a vendor or operator power |
| **Vendor roles** (vendor support; on the hosted service, the platform operator) | our staff | **never the customer's IT for itself**: on the hosted service only through the operator's own connection and the setup step; on premises only through a support window the customer opens (below) | through a customer's connection by group name |

**How it is enforced** (each is a check in code, with a negative test):

**First: every role has a kind, and a role without one fails closed** (E A3). The app's catalogue declares a kind for
each role. Start-up refuses a catalogue with a role of no kind (`IDN_ROLE_KIND_MISSING`, a `PlatformCode`). There is
no default kind, so an undeclared role can never fall into "customer admin". Before C6 starts, the app's own plan must
list which of its roles are which kind, today's platform-wide (`entity_id` `*`) roles included: any of those that is
really staff or operator power is customer-grantable today (D-053 finding b). That list is signed off as an entry
condition of phase 1. It lives in the app's plan, not here, because platform-core names no product.

1. **The grant screens and the setup file** refuse a vendor role for any group of a customer connection
   (`IDN_ROLE_KIND_REFUSED`). The refusal sits in platform-core's grant stores, below every screen, so no app path can
   skip it.
2. **Admission** gives vendor roles only to:
   - a person of the installation's **operator connection** (hosted), a connection that belongs to no customer;
   - or the person named in an open **support window** (on premises), by immutable ID (below).
3. **Permanent group IDs are mandatory, for every role kind** (owner 2026-12-21 00:32, D-053). No group name ever
   grants anything:
   - a grant stores only the provider's permanent group ID (Entra object ID, Okta group ID, AD `objectGUID` or SID,
     LDAP `entryUUID`, a SAML attribute carrying one of these). The name is shown beside it, for people only;
   - each connection declares the ID form it expects (GUID, SID, Okta ID). The test sign-in refuses a connection
     whose groups don't have that form (`IDN_TEST_GROUP_IDS_MISSING`, new), so a connection that sends only names
     can't be activated. There is no fallback to names;
   - **the form is checked when a grant is written too** (E B1): a group typed on the IT Admin screen or in the setup
     file that does not have its connection's declared form is refused before it is stored
     (`IDN_GROUP_ID_WRONG_FORM`). C's `GroupId.require` refuses only what is plainly a name (spaces, `/`, `\`, `,`),
     so a bare `Finance` passes it; the declared form does not. At admission, a value from the token that does not
     have the connection's form grants nothing;
   - **LDAP DNs and SAML values shaped like paths count as names** (owner 09:45, question 12: never permanent
     authorisation identifiers): a DN such as
     `CN=Finance,OU=Groups,…` or a path such as `/Finance/Admins` names a group by where it sits, and both can be
     renamed. They are never stored, granted or matched; LDAP resolves DNs to IDs at sign-in (section 12);
   - **a grant belongs to its connection** (E B5), not only to the customer and product. A customer with an LDAP and
     an OIDC connection cannot see an ID from one directory match a grant written for the other (SIDs and Okta IDs
     come from different namespaces);
   - no conversion of old name grants (owner 01:36): they grant nothing, and IT maps the IDs at set-up. The
     platform-core part is C's D-053 fix (a grant stored as `id:<ID>`, matched only as an ID), which this design
     builds on.
4. **Roles are read per request from the database** (the session holds groups, not roles), so a revoked grant counts
   at the next request.
5. **D-046's lesson:** a platform or vendor role is never derived from a group name that two connections could share.
   The operator connection is a different connection with its own key.
6. **The operator connection sits inside the one-key rule** (E A4, hosted). Section 16's unique key covers it as well:
   no customer connection may have the operator's key (issuer / entity ID / LDAP URL, audience), checked at
   activation and in every lookup (`IDN_CONNECTION_KEY_IN_USE`). No customer screen or setup file can create or
   change the operator connection; only the operator's own setup step can. Otherwise a customer that registers the
   operator's issuer would rebuild D-046 at the vendor level.

**Vendor support access on premises:** **deferred and disabled in the first release (owner 09:45, section 28).** In
R1 no role of vendor kind can be granted and admission gives a vendor role to nobody; support is the diagnostic bundle
plus troubleshooting the customer controls. The design below is kept for when it is built.

- **Off by default.** No vendor account, password, key or back door ships in the product. None is created by the
  setup command.
- **The customer's IT opens a window** on the IT Admin screen. That needs a customer admin role with MFA. It
  states:
  - who: **by default the window's own time-limited local support account**, created for the window with MFA
    (section 13). A guest in the customer's directory is allowed only when IT chooses it, and is then named by its
    immutable person ID `(connection, subject)` (E A2), never by e-mail address, display name or user name, which the
    directory can give to someone else while the window is open;
  - **who may not be the window's person** (E A1): the IT admin who opens it, and anyone who holds a customer admin
    role or an entity role of that customer. Checked when the window opens and at every admission under it
    (`IDN_SUPPORT_WINDOW_PERSON_REFUSED`). Otherwise customer IT could name itself or a colleague and hold vendor
    roles, which this section's table rules out;
  - how long: at most 72 hours, renewable, **with at most 7 days in total** (E A5); after that a new window with a new
    reason is needed (question 10). Every renewal is audited;
  - what scope: by default diagnostics and settings only, no documents. Documents only per entity, ticked by IT and
    **approved by a second person** (E A6): that entity's business admin, or a second customer IT admin, never the
    opener;
  - why: a reason.
- **When the window ends** (or IT closes it early), the person's sessions are deleted and any local support account
  is switched off. Admission refuses vendor roles outside a window (`IDN_SUPPORT_WINDOW_CLOSED`).
- **Audited:** opening, changing and closing the window, every sign-in, and every action under it (section 15), with
  an alert to the customer's channel.
- **Tests:**
  - no vendor role without a window;
  - a window that has ended refuses at the next request;
  - a customer admin cannot grant a vendor role;
  - a group named like the operator's group gets nothing;
  - the emergency administrator holds no vendor role;
  - nothing in a fresh installation can sign in as the vendor;
  - IT opens a window for itself, or for another IT admin, or for a holder of an entity role: refused;
  - the window's guest is given a new e-mail address or display name in the directory mid-window: nothing changes,
    and a different person with the old address gets nothing;
  - a renewal past 7 days in total: refused;
  - documents ticked for a window without the second person's approval: not reachable;
  - a role with no kind in the catalogue: the app refuses to start;
  - a customer connection with the operator's key: refused at activation and in every lookup;
  - a grant whose group lacks the connection's declared form (a bare name such as `Finance`, a DN, a path): refused
    when written; such a token value grants nothing;
  - an ID granted on one connection, sent by the customer's other connection: no role.

## 15. The sign-in audit (D-048)

**Events** (one per occurrence):

- sign-in succeeded or refused (with the `IDN_LOGIN_*` code);
- MFA passed or refused;
- signed out;
- session expired or revoked (with who revoked it);
- lock-out;
- recovery started or finished;
- a grant or role change, and a connection drafted, tested, activated, rolled back or discarded;
- a support window opened, changed, renewed or closed;
- the emergency administrator enabled, used or ended;
- **the refused attempts** (E E3), which are what the audit exists to show: an attempt to grant a vendor role
  (`IDN_ROLE_KIND_REFUSED`), a grant refused for its group form, a support window refused for its person, a CSRF or
  `Origin` refusal, a bearer token on a browser route or a cookie on a machine route, a SAML response from another
  browser, an OIDC callback on the wrong connection, and a back-channel logout with the sessions it ended.

**Fields:**

- the time (UTC) and the reference ID (`ReferenceId`, the request's `X-Request-Id`);
- the customer's tenant ID, and the entity when there is one;
- the connection ID and provider type;
- the **immutable person ID** `(connection, subject)`;
- the effective roles at the event;
- the outcome code;
- the source address, **taken only from the configured trusted proxy** (E E4): the address the proxy saw, never a
  client-supplied `X-Forwarded-For`, so a forged address is never written into the audit.

For a refused sign-in with an unknown name, only a keyed fingerprint of the typed name is recorded (`Fingerprinter`).
A typed "user name" is sometimes a password.

**Never recorded:**

- passwords, OTP codes, recovery codes;
- tokens (ours or the customer's), raw claims, assertions or LDAP answers;
- a group's name where the ID is enough.

**Protected against change:**

- insert-only, with UPDATE / DELETE / TRUNCATE refused by trigger even for the owner (as for model governance's
  `mg_` tables);
- each row carries the SHA-256 of the one before, with a daily chain check (as for the erase log);
- **one line, whatever the number of instances** (E E2): each insert takes the chain's head under a transaction-level
  advisory lock and a single sequence numbers the rows, as the erase log does, so two rows never chain to the same
  predecessor;
- **a copy outside the database** (E E1): every event also goes to the installation's SIEM through `platform-syslog`
  (already built), and the chain head is written there and to the erase log's file area every hour. The database
  owner can drop a trigger or cut the tail and keep the chain consistent; the copy outside then shows the cut;
- kept for the customer's retention, 400 days by default. **Old rows leave only through an owner-run purge function**
  (E E5), run as the schema owner with a floor of 400 days, as `mg_purge_measures` does for model governance; the
  runtime user has no DELETE.

**Where it lives:**

- **platform-core** defines the events and the record (`SignInEvent`, `SignInAudit` port), emits them from the
  providers, the session wiring, the grant stores and the support windows, and offers an insert-only table
  `idn_signin_audit`.
- **The app** uses the platform table (E E5). Wiring the port into the app's own audit instead is allowed only once
  phase 1 has shown that audit to be insert-only, chained and copied outside in the same way; until then, the platform
  table. Either way, the app's audit screen shows the events.

## 16. Tenant isolation at every layer, and role changes during a live session

**The rule:** every layer that holds or serves a customer's data checks the customer itself, from the session or the
machine token, and a gap in one layer is caught by the next. D-046 is the worked example: one lookup was the only wall.

| Layer | Rule | Today / to do |
|---|---|---|
| Sign-in | **One login connection, one customer.** The connection key (provider type, issuer / entity ID / LDAP URL, audience) is unique per product across customers **and the operator connection** (section 14, E A4): a partial unique index over ACTIVE rows on a stored **normalised** key: an issuer or SAML entity ID with scheme and host lower case, default port dropped, trailing slash ignored, path case kept (E's D-046 test 12); an LDAP URL the same way, with the default ports 389 and 636 dropped (E C5). Every lookup refuses a key that two customers match | 1.4.1 (C's #141) refuses shared keys in the lookups, in the same statement, and at activation under a lock; the index is the lasting form (identity schema, phase 1) |
| Session | The customer is set from the connection, never from the login page's choice or a request parameter. **If the hosted service picks the customer by address** (`<customer>.<host>`, question 2), every request also checks that the session's customer is the customer the host names (E C4): host-only cookies keep a browser from sending one customer's cookie to another's host, but a script or tool can | new |
| API, both chains | Every request: the session's or token's customer equals the entity's customer; the chosen entity re-checked (`X-Selected-Tenant-Id`); deny by default | entity check today; customer check new |
| Database | Every row carries its entity. A second wall: PostgreSQL row-level security, with customer and entity set per transaction (question 6, optional) | entity columns today |
| Document storage | Files sealed under the entity's own key (`CRYPTO_WRONG_ENTITY`) | platform-crypto; the app's storage to use it |
| Search indexes | Filtered by entity in the query itself; fingerprints per customer | app |
| Caches | Keys start with customer and entity | app and platform (review) |
| Background jobs | Each item carries its entity; the job sets and clears the context | partly |
| Sessions | Deleting by customer or connection ends every session of it; one customer's session can never be found by another's index | new |
| Audit and logs | Customer and entity on every line | today |

**Role and tenant changes during a live session:**

| Change | When it counts |
|---|---|
| Grant changed in the app (group → role) | next request (roles read per request, short cache ≤ 30 s, cleared on change) |
| Person removed from a group in the customer's system | next sign-in (≤ the absolute limit), or at once when IT signs the person out; with question 8, at the next upstream refresh (≤ 15 min) |
| Person disabled in the app, connection deactivated, customer suspended, licence slot removed | next request: the per-request validity check refuses (section 7, E D2); the matching sessions are then deleted |
| Support window ended | next request |

**Negative tests:** two customers on one installation with the same group names, issuers, user names and e-mail
addresses, each attacking the other through every route, job and search. E's D-046 reproduction is kept as a
regression suite.

## 17. Keys and secrets that remain

There are no token signing keys, because the app issues no tokens. What remains:

- **The SAML SP signing and decryption key per connection:** sealed with `ValueCipher` under the customer's keys,
  CURRENT / NEXT / RETIRED, as for the integrations' client certificates.
- **The OIDC client secret by secret reference, or the `private_key_jwt` key:** handled the same way.
- **The LDAP service account password:** by secret reference.
- **TOTP secrets:** `ValueCipher`. Password hashes are not secrets but are never shown.
- **The `id_token_hint` kept for RP-initiated logout** (and the refresh token, if question 8 is yes): sealed with
  `ValueCipher` in the session (E D8).

## 18. Replacing today's sign-in, and rollback

**Owner 2026-12-21 01:36 (pre-production rule):** there are no production installations, so the new sign-in
**replaces** today's direct OIDC sign-in in one release. There is no second mode, no transition window, no mapping of
old person IDs and no conversion of old grants. What this removes is listed in section 25.

**What an installation does:**

1. **Install the release.** The browser signs in through the app from then on. The SPA's token code is gone, and the
   machine chain runs on its own routes.
2. **Set up the login connection** (once):
   - IT registers the app at its login system as a **confidential web client**, with the redirect URI from section
     10;
   - IT enters the client ID and secret reference on the IT Admin screen, maps **permanent group IDs** (section 14),
     and the test sign-in passes.

   Until this is done, nobody can sign in through the browser. That fails closed, and it is the install guide's first
   step.
3. **Person IDs** are `(connection, subject)` from the first sign-in. Nothing is carried over from the old
   `(issuer, sub)`: the audit keeps its old rows as they are, and new rows use the new ID.

**Rollback** is a release rollback, as for any release: the previous version from its own install bundle, with the
database restored from the backup taken before the upgrade (the upgrade guide's standing first step). Nothing in this
design keeps the old sign-in alive for it.

**Real dependencies kept:** the machine routes (push-API intake, the scan bridge), which exist today and keep their
bearer chain unchanged (section 9).

## 19. Licences, vulnerability scanning, supply chain

| Library | Licence | Where from |
|---|---|---|
| Spring Security 7.2 (incl. OIDC client, SAML, LDAP), Spring Session 4.2.0, Spring LDAP 4.2 | Apache-2.0 | Maven Central |
| OpenSAML 5.2.3 (`org.opensaml`), Shibboleth support libraries (`net.shibboleth`) | Apache-2.0 per the project; its POMs declare no `<licenses>` (verified), so the jars' licence files are to be read before use (not verified) | **Shibboleth repository only**; Shibboleth does not publish to Central (verified) |
| OpenSAML's dependencies (Apache Santuario `xmlsec` and others in `opensaml-saml-impl`'s POM) | Apache-2.0 (not verified per artifact) | Central |
| Bouncy Castle 1.87 | MIT | Central |
| UnboundID LDAP SDK (if chosen) | Apache-2.0 (one of the licences offered) | Central |

**The restricted repository:**

- Maven 3.9's remote repository filter, by group ID, limits the Shibboleth repository to `org.opensaml` and
  `net.shibboleth` (the exact property names are to be proven in CI; not verified).
- `checksumPolicy=fail` on it.
- SAML is a **separate module**, so an app without SAML never needs the repository.

**Scanning:**

- Dependabot and GitHub dependency alerts, plus a dependency check in CI (question 7), and a CycloneDX SBOM per
  release.
- A High or Critical finding in a sign-in dependency blocks the release.
- OpenSAML's advisories come from Shibboleth, not GitHub, and are watched by hand.

## 20. Automated tests: integration, regression, negative security tests

**Integration, every CI run, no internet:**

- OIDC: `MockIssuer` as the customer's system, driven over HTTP through `oauth2Login`.
- LDAP: UnboundID's in-memory server, with LDAPS and StartTLS.
- SAML: a test IdP built from OpenSAML in the testkit.
- Local accounts.
- Spring Session JDBC on a throwaway PostgreSQL, with two app instances sharing it.

**Interoperability, before a release:** Entra ID and Okta developer tenants, AD FS or a Keycloak SAML realm, Samba AD,
OpenLDAP.

**Regression:**

- Today's `e2e-oidc` journeys, rewritten for the session sign-in (the token flow they tested is removed).
- Every refusal code has a test.

**Negative security tests, each a written attack that must fail:**

- **Session:**
  - a fixed session ID before sign-in;
  - a stolen cookie after sign-out;
  - a session past the absolute limit;
  - a cookie on a machine route, and a bearer token on a browser route;
  - a state-changing call without CSRF, with a wrong `Origin`, with neither `Origin` nor `Referer`, or cross-site;
  - a CSRF value planted as a cookie from a sibling subdomain;
  - polling only, no person action: signed out at the idle limit;
  - a customer suspended, a connection deactivated, a person disabled or a slot removed with the session's index rows
    left in place: refused at the next request by the validity check;
  - the session ID unchanged after an MFA step-up or a support window opening: fails;
  - a flood of anonymous `/login` hits: rate-limited, and the pre-login rows go after 10 minutes;
  - on the hosted service by address: customer A's session cookie sent to customer B's host by a script: refused.
- **OIDC:** a wrong `state` or `nonce`; a code without its verifier; a redirect URI one character off; an ID token from
  another issuer or audience; `alg=none`; a callback on another connection than the one that started it, and an `iss`
  that is not the connection's (mix-up); a back-channel logout token from connection X naming a `sub` that also exists
  on connection Y (only X's session ends), and the same token twice; a token with the Entra overage link: no groups.
- **Machine chain:** a person's ID token, and an access token issued to the web client, presented to a machine route:
  refused; a connection whose web client ID equals the machine audience: activation refused; a path on no route list,
  the actuator included: denied.
- **SAML:**
  - an unsigned assertion, signature wrapping, a replay on a second instance;
  - an IdP-initiated response, an expired `NotOnOrAfter`, an assertion for another SP;
  - an assertion issued for customer A's connection posted to customer B's connection that trusts the same IdP
    certificate;
  - a valid response posted into another browser (no pre-login cookie, or another one);
  - a group attribute carrying names or paths: the connection cannot be activated;
  - XXE, SHA-1.
- **LDAP:** filter injection (`*)(uid=*`), an empty password, special characters in a DN, a certificate for another
  host; a group DN that cannot be resolved to its ID grants nothing; a group renamed or moved keeps its grant (same
  ID), and a new group given the old DN gets nothing; `ldap://HOST:389` and `ldap://host` are one key.
- **Connections:** disable a person, replace the connection by a draft, activate it: the person is still refused.
- **Local accounts:** lock-out, a reused TOTP code, a reused recovery link, enumeration by timing or message.
- **Role separation and support windows:** the section 14 list.
- **Audit:**
  - no secret in any audit row, checked by scanning rows for the test passwords and tokens;
  - UPDATE and DELETE refused;
  - a broken chain detected;
  - two instances inserting at once: one chain, no fork;
  - the tail cut by the database owner: detected against the head kept outside;
  - a forged `X-Forwarded-For` from the client: the audit keeps the proxy's address;
  - every refusal listed in section 15 writes its event.
- **Tenant isolation:** the section 16 attacks.

**Load:** sign-in peaks, and the session table's per-request reads and writes measured at the expected request rate.
That is the open cost question of section 4.

## 21. Disconnected (air-gapped) installations

- **Nothing calls the internet.** Sessions, accounts and the audit are in the existing database; secrets go through
  the existing key service.
- **The breached-password list** is shipped as a file with each release.
- **SAML metadata** can be uploaded as a file. **OIDC discovery and JWKS** come from the customer's system on the local
  network through `platform.outbound.*`.
- **Certificates** are checked against the installation's private CA. OCSP / CRL checks are a setting (question 9).
- **The build:** OpenSAML through an internal Maven mirror carrying the group filter; `scripts/build-release.*`
  offline.

## 22. The owner's constraints

- **Product independence:** platform-core gets only generic modules: providers, session wiring, local accounts, role
  kinds, audit events, tests. No product name, screen, role or workflow.
- **The app's permissions, document rules and workflows stay in the app** (`EntityRoleCatalog` as today, now with a
  kind per role). The sign-in only says who the person is, for which customer, and in which groups.
- **No mandatory extra server, container or database:** everything runs in the app process and the existing database
  and key service.
- **No major framework upgrade:** none needed (section 6).
- **Migration and rollback:** none beyond a release rollback (section 18, owner 01:36).

## 23. Threat model

Assets:

- documents and case data per entity;
- people's credentials;
- live sessions;
- customer configuration (connections, secrets by reference);
- role grants and support windows;
- the audit.

| STRIDE | Threat | Where | Control (section) |
|---|---|---|---|
| Spoofing | Stolen session cookie | browser | `HttpOnly`, `Secure`, `__Host-`, idle and absolute limits, revocation at the next request, sign-out clears it (7, 8) |
| Spoofing | Session fixation | sign-in | new ID at sign-in (7) |
| Spoofing | Forged or replayed SAML assertion | SAML | assertion signature, allow-list, `InResponseTo` from the database, replay cache, IdP-initiated off (11) |
| Spoofing | Forged ID token, mixed-up `state` / `nonce` | OIDC | signature from the customer's JWKS, issuer / audience / `nonce`, PKCE (10) |
| Spoofing | Password guessing, credential stuffing | local, LDAP | throttling, lock-out, blocklist, MFA (12, 13) |
| Spoofing | LDAP empty-password bind | LDAP | refused before the call (12) |
| Spoofing | Person of customer A through a connection shared with B | sign-in | one connection, one customer, in the schema and every lookup (16, D-046) |
| Spoofing | Machine token used as a person, or a person's token as a machine | API | separate chains by route; `IDN_PUSH_NOT_MACHINE`; bearer refused on browser routes (9) |
| Tampering | Cross-site request with the cookie | API | CSRF token, `SameSite=Lax`, `Origin` check (7) |
| Tampering | LDAP filter or DN injection | LDAP | RFC 4515 / 4514 escaping, fixed templates (12) |
| Tampering | XXE, signature wrapping | SAML | hardened parser, size limit, wrapping tests (11, 20) |
| Tampering | Changed audit rows | audit | insert-only by trigger, hash chain, daily check (15) |
| Repudiation | Denied administrator or vendor action | IT Admin, support window, emergency admin | audit per event with immutable IDs (15) |
| Information disclosure | Token theft by script | browser | no token in the browser (4) |
| Information disclosure | Database copy gives live sessions | session table | hashed session IDs (proposal), DML-only user, short idle limit (7) |
| Information disclosure | Java deserialisation from the session table | session table | JSON attributes, own types only (7) |
| Information disclosure | One customer's data in another's search, cache, job or session | data layers | section 16 table; negative tests |
| Information disclosure | Account enumeration | login, recovery | same answer and timing (13) |
| Information disclosure | Secrets in the audit or logs | audit | never-recorded list, scan test (15, 20) |
| Denial of service | Lock-out of a real person | local | per account and per address, delays, administrator unlock (13) |
| Denial of service | Session table load | database | measured (20); purge with one instance at a time |
| Elevation of privilege | Customer IT grants itself a vendor role | grants | role kinds enforced in the grant stores (14) |
| Elevation of privilege | Group named like the operator's | admission | vendor roles only from the operator connection or a support window, by group ID (14, D-046 finding 2) |
| Elevation of privilege | Hidden vendor account | product | none ships; support only through a window the customer opens (14) |
| Elevation of privilege | Emergency administrator left on | on premises | off by default, time-limited, MFA, alert, no vendor role (13) |
| Elevation of privilege | Customer IT opens a support window for itself or a colleague | support window | the window's person is never the opener, a customer admin or an entity-role holder; a local support account by default; immutable person ID; 7-day cap; second approver for documents (14) |
| Elevation of privilege | A role the catalogue gave no kind | role catalogue | start-up refused, no default kind; the app's role list signed off before C6 (14) |
| Elevation of privilege | A customer connection with the operator's key | hosted | the operator connection inside the one-key index and every lookup (14, 16) |
| Elevation of privilege | A bare group name, DN or path that passes the plain-name check | grants, LDAP, SAML | the connection's declared ID form checked at write time and at admission; LDAP DNs resolved to IDs; a grant belongs to its connection (11, 12, 14) |
| Spoofing | A person's web-client token used on the machine chain | API | machine audience never a web client ID; ID tokens refused (9) |
| Spoofing | IdP mix-up between two connections | OIDC | callback bound to the connection stored with `state`; RFC 9207 `iss` (10) |
| Spoofing | One customer's SAML assertion at another customer's connection | SAML | SP entity ID and ACS per connection, matched with `InResponseTo` (11) |
| Spoofing | Login CSRF: an insider's SAML response posted into a colleague's browser | SAML | pre-login cookie bound to the stored request (7) |
| Spoofing | A disabled person returns after the connection is replaced | sign-in | stable connection ID across replacement (5) |
| Tampering | A planted CSRF cookie from a sibling subdomain | browser | CSRF token kept in the session, not in a cookie (7) |
| Tampering | Audit tail cut, or chain forked by two instances | audit | head kept outside the database; one locked sequence (15) |
| Repudiation | Forged source address in the audit | audit | address only from the trusted proxy (15) |
| Denial of service | Back-channel logout token ends another connection's sessions | logout | scoped to `(connection, sub/sid)`, `jti` replay check (8) |
| Denial of service | Pre-login session flood | session table | 10-minute life, rate limit, own purge (7) |
| Elevation of privilege | An unattended browser stays signed in through polling | session | idle time moved only by person actions (7) |
| Elevation of privilege | Revocation that relies on an index that may not exist | session | validity checked on every request; deletion is clean-up (7) |

### Revision 4: where each item of E's security read is answered

| Item | Section | | Item | Section |
|---|---|---|---|---|
| A1 window person not the opener, an admin or an entity-role holder | 14 | | D1 polling keeps no session alive | 7 |
| A2 window person by immutable ID | 14 | | D2 validity on every request | 7, 16 |
| A3 a role without a kind fails closed; the app's list | 14 | | D3 person ID survives a connection replacement | 5 |
| A4 operator connection inside the one-key rule | 14, 16 | | D4 SAML response bound to the browser | 7 |
| A5 renewals capped at 7 days | 14 | | D5 CSRF token in the session | 7 |
| A6 second approver for documents | 13, 14 | | D6 neither `Origin` nor `Referer`: refused | 7 |
| A7 new session ID when powers rise | 7 | | D7 pre-login sessions short, limited, purged | 7 |
| B1 ID form checked when written and at admission | 14 | | D8 `id_token_hint` sealed | 8, 17 |
| B2 SAML: no name fallback | 11 | | E1 audit copy and chain head outside | 15 |
| B3 LDAP DNs resolved to IDs | 12 | | E2 one chain across instances | 15 |
| B4 Entra overage = no groups | 10 | | E3 refusals audited | 15 |
| B5 a grant belongs to its connection | 14 | | E4 source address from the trusted proxy | 15 |
| C1 SAML SP entity ID and ACS per connection | 11 | | E5 platform table; purge function | 15 |
| C2 OIDC callback on its own connection, `iss` | 10 | | F1 machine audience, ID tokens refused | 9 |
| C3 back-channel logout scoped, `jti` | 8 | | F2 a chain for the public sign-in routes; deny the rest | 9 |
| C4 per-request host check | 16 | | Tests for every item | 14, 20 |
| C5 LDAP URL normalised in the key | 16 | | | |

## 24. What goes in platform-core and what in the app

**platform-core** (new modules, product-neutral, package `com.documentplatform.identity.login`):

| Module | What |
|---|---|
| `platform-identity-login` | `SignInProvider` and outcomes; the person ID; local accounts (Argon2id / PBKDF2, policy, blocklist, TOTP, recovery); the LDAP provider; role kinds and their checks; support windows; `SignInEvent` / `SignInAudit`; `IDN_LOGIN_*` codes |
| `platform-identity-login-saml` | the SAML provider, database request store, replay cache, algorithm allow-list. Separate so only SAML apps need the Shibboleth repository |
| `platform-identity-login-spring` | the browser chain (session, CSRF token in the session, fixation and renewal when powers rise, headers), the public sign-in chain, Spring Session JDBC with hashed IDs, idle time from person actions, absolute limit, the per-request validity check and index-based revocation, `oauth2Login` registrations from the database, logout (RP-initiated, back-channel, SAML), a helper for the machine chain's route split, `platform.identity.login.*` settings |
| `platform-identity-jdbc` (new schema version) | the one-customer key on the normalised issuer, entity ID and LDAP URL (operator connection included), stable connection IDs across replacement, connections per type, grants per connection, session tables, SAML request and replay tables, local accounts, support windows, the insert-only audit table |
| `platform-identity-testkit` | in-memory stores, the test SAML IdP, the UnboundID test directory, `MockIssuer` as today |

**The app:**

- the login page (look, texts, the customer choice);
- the IT Admin forms per provider type, local accounts, support windows;
- the SPA without its token code (cookie and CSRF only);
- the machine and browser route lists;
- its role catalogue with kinds;
- its audit screen;
- the emergency administrator command;
- its own isolation checks (search, caches, storage, jobs) with the section 16 tests.

## 25. Estimates

Person-days of focused engineering, as ranges.

**Assumptions:**

- the owner approves this note with at most small changes;
- Entra ID and Okta developer tenants are available;
- no external security vendor;
- the owner's review time and the D-046 1.4.1 work are excluded.

The reuse column is what each component builds on; nothing there is rebuilt.

### Implementation, by component

| # | Component | Where | Reuses | Mandatory | Days |
|---|---|---|---|---|---|
| C1 | Identity schema version: one-customer key (operator connection and LDAP URL included), stable connection IDs, grants per connection, connections per type, sessions with own index rows, SAML request / replay, local accounts, support windows, audit table and purge function | platform | identity-jdbc, the schema step, `SchemaCheck`, 1.4.1's guards | yes | 5–7 |
| C2 | Provider interface, outcomes, person ID, codes | platform | `AuthenticatedIdentity`, admission (`EntityMembershipResolver`, `PlatformGroupAuthorization`) | yes | 2–3 |
| C3 | Browser session: chain, Spring Session JDBC, hashed IDs, idle time from person actions, absolute limit, per-request validity check, revocation by index, CSRF token in the session, `Origin` / `Referer`, fixation and renewal when powers rise, pre-login limits, SAML pre-login cookie, headers | platform | Spring Security, Spring Session (Boot-managed) | yes | 8–12 |
| C4 | OIDC on the server: registrations from the database, PKCE + `nonce`, mix-up defence (callback connection, `iss`), secret or `private_key_jwt`, RP-initiated logout with a sealed hint, back-channel logout scoped to the connection with `jti` replay | platform | `OidcTestSignIn`, `IssuerFetch`, platform-outbound, `IntegrationCredentials`' key pattern, `MockIssuer` | yes | 5–7 |
| C5 | Machine chain on its own routes; bearer refused on browser routes; machine audience never a web client ID, ID tokens refused; the public sign-in chain and deny-by-default | app, platform helper | today's resource server chain, `PushCaller`, `RequiredAudienceValidator`, bindings | yes | 3–4 |
| C6 | Role separation: role kinds (none fails closed), refusals in the grant stores, the ID form per connection checked at the test sign-in, at write time and at admission, support windows (person rules, immutable ID, 7-day cap, second approver) | platform, app | `EntityRoleCatalog`, `GrantHistory`, the grant stores, `PlatformGroupAuthorization`, C's D-053 fix (`id:` grants) | yes | 6–9 |
| C7 | Sign-in audit (D-048): events incl. refusals, port, insert-only chained table with one locked sequence, copy and chain head outside (syslog), purge function, source address from the trusted proxy | platform | `ReferenceId`, the model-governance triggers and purge function, the erase log's chain, `platform-syslog` | yes | 4–5 |
| C8 | LDAP / AD provider, group DNs resolved to IDs | platform | D's `LdapTestSignIn`, the private CA setting | yes (approved 21:14) | 5–7 |
| C9 | Local accounts, TOTP, recovery, emergency administrator (platform part) | platform | `ValueCipher`, platform-notifications for links, Bouncy Castle | yes (approved 21:14) | 7–10 |
| C10 | SAML provider, separate module, repository filter, request store, replay cache, metadata refresh, SP entity ID and ACS per connection | platform | D's `SamlTestSignIn`, Spring Security SAML | yes (approved 21:14) | 8–13 |
| C11 | The app's screens: login page, IT Admin forms per type, local accounts, support windows with their approvals | app | today's draft → test → activate → rollback screens | yes | 10–15 |
| C12 | The app's frontend: `auth.ts`'s token code removed, cookie + CSRF | app | today's API client | yes | 2–3 |
| C13 | Guides and design updates | both | the existing guides | yes | 3–4 |
| | **Mandatory implementation** | | | | **68–99** |

**Optional (not in the total):**

| Component | Days |
|---|---|
| Passkeys / WebAuthn | 4–6 |
| Row-level security as a second wall (question 6) | 5–8 |
| Entra group overage through Microsoft Graph (question 4) | 2–3 |
| Upstream refresh to catch group changes within a session (question 8) | 2–3 |
| OCSP / CRL checks (question 9) | 2 |

### Security hardening and production readiness (all mandatory)

| Part | Days |
|---|---|
| Negative security suite (section 20) incl. role separation, audit and isolation attacks, and E's revision-4 tests | 10–15 |
| Interoperability: Entra ID, Okta, AD FS / another SAML IdP, Active Directory, OpenLDAP | 5–8 |
| Several instances, failover, session table load, key service down | 3–5 |
| SAML certificate and SP key rotation drill | 1–2 |
| Clean install from scratch, and a release rollback (previous version + database backup) | 1–2 |
| Air-gapped install proof | 2–3 |
| Threat model review by an independent session, fixes | 3–5 |
| Supply chain: repository filter proof, SBOM, dependency check, OpenSAML licence review | 2–3 |
| **Total** | **27–43** |

**Altogether: 95–142 person-days** (implementation 68–99, hardening 27–43). Revision 4 added 13–17 for E's
security read, MUSTs and SHOULDs together (implementation +11–14, hardening +2–3).

### The authoritative numbers (revision 4, reconciled for the owner 2026-12-21 09:12)

**Owner 09:45: the architecture is approved, this full scope is not. The first release is R1 (section 28, 46–67
person-days).** The numbers below remain the reference for the whole roadmap.

**This table is the one set of estimates. Every other figure in this note, section 4 and section 27 included, is derived
from it.** The figures earlier revisions gave are only in "How the total moved", marked superseded.

| | Person-days |
|---|---|
| Implementation (C1–C13 above) | **68–99** |
| Hardening and production readiness (above) | **27–43** |
| **Total, mandatory** | **95–142** |
| Optional (not in the total) | 15–22 |

The same total split by delivery milestone (section 27 defines M1–M5):

| Milestone | Implementation | Hardening | Total |
|---|---|---|---|
| M1 Sessions with OIDC, on premises | 37–51 | 17–25 | **54–76** |
| M2 Local accounts and break-glass | 11–16 | 1–2 | **12–18** |
| M3 LDAP / Active Directory | 6–9 | 2–3 | **8–12** |
| M4 SAML 2.0 | 10–17 | 6–11 | **16–28** |
| M5 Hosted service (only when it is built) | 4–6 | 1–2 | **5–8** |
| **All** | **68–99** | **27–43** | **95–142** |

How each component's days are split between the milestones:

| Component | Days | M1 | M2 | M3 | M4 | M5 |
|---|---|---|---|---|---|---|
| C1 schema | 5–7 | 4–5 | 0–1 | | | 1 (operator connection in the key) |
| C2 interface | 2–3 | 2–3 | | | | |
| C3 browser session | 8–12 | 7–10 | | | 0–1 (SAML pre-login cookie) | 1 (per-request host check) |
| C4 OIDC | 5–7 | 5–7 | | | | |
| C5 machine chain | 3–4 | 3–4 | | | | |
| C6 role separation | 6–9 | 4–6 | 1 (local support accounts) | | | 1–2 (operator connection) |
| C7 audit | 4–5 | 4–5 | | | | |
| C8 LDAP | 5–7 | | | 5–7 | | |
| C9 local accounts | 7–10 | | 7–10 | | | |
| C10 SAML | 8–13 | | | | 8–13 | |
| C11 the app's screens | 10–15 | 5–7 | 2–3 | 1 | 1–2 | 1–2 (customer choice) |
| C12 the app's frontend | 2–3 | 2–3 | | | | |
| C13 guides | 3–4 | 1 | 1 | 0–1 | 1 | |
| **Implementation** | **68–99** | **37–51** | **11–16** | **6–9** | **10–17** | **4–6** |

| Hardening part | Days | M1 | M2 | M3 | M4 | M5 |
|---|---|---|---|---|---|---|
| Negative security suite | 10–15 | 6–8 | 1–2 | 1 | 1–2 | 1–2 |
| Interoperability | 5–8 | 2–3 (Entra ID, Okta) | | 1–2 (AD, OpenLDAP) | 2–3 (AD FS or another IdP) | |
| Several instances, failover, load, key service down | 3–5 | 3–5 | | | | |
| SAML certificate and SP key rotation drill | 1–2 | | | | 1–2 | |
| Clean install and release rollback | 1–2 | 1–2 | | | | |
| Air-gapped install proof | 2–3 | 2–3 | | | | |
| Threat model review by an independent session, fixes | 3–5 | 2–3 | | | 1–2 | |
| Supply chain | 2–3 | 1 (SBOM, dependency check) | | | 1–2 (repository filter, OpenSAML licence) | |
| **Hardening** | **27–43** | **17–25** | **1–2** | **2–3** | **6–11** | **1–2** |

**Not in these numbers:** an external penetration test before the first customer goes live (parked in the backlog
for exactly that point; a vendor would cost money, so it is the owner's call); the owner's review time; the D-053
clarification and 1.4.1 (prerequisites, section 27).

### How the total moved (superseded figures, kept only to explain the change)

| When | Implementation | Hardening | Total | Why |
|---|---|---|---|---|
| Revision 3, before the pre-production rule (`ccb5729`) | 60–90 | 27–43 | 87–133 | – |
| Revision 3, after the rule (`74e618d`) | 57–85 | 25–40 | 82–125 | compatibility layers removed (below) |
| **Revision 4 (`12d5195` and later): current** | **68–99** | **27–43** | **95–142** | E's security read: +11–14 implementation, +2–3 hardening |

The owner's brief of 2026-12-21 quoted 82–125, the revision-3 figure; revision 4 had replaced it. Section 4 also
still said 57–85 until this reconciliation.

**What the pre-production rule removed (owner 2026-12-21 01:36):**

| Dropped | Only there for | Saving |
|---|---|---|
| The `browser-sign-in` setting with two modes (`TOKENS` / `SESSION`), the SPA keeping its token code for a rollback window of two minor releases, and the regression run of the old flow | installations already on the old sign-in: none in production | C11 1 day, C12 1–2 days |
| Mapping old person IDs (`(issuer, sub)` → `(connection, subject)`, Entra's pairwise `sub` → `oid`) | keeping person IDs of existing installations | inside C11 / C12 |
| Converting today's name grants to IDs at the switch (look-up, IT confirmation, blocking rules) | existing grants written as names | C6 1–2 days |
| The migration rehearsal on a copy of a real installation, and the mode-switch rollback drill | the same | hardening 3–5 days, replaced by a clean-install and release-rollback proof of 1–2 |
| Revision 3's owner question 12 (the rollback window; question 12 is now a different one) | the same | – |

**Kept, because a real dependency or a security requirement needs them:** the machine chain on its own routes
(push-API intake and the scan bridge exist today); role separation and vendor support windows; the D-048 audit;
permanent group IDs (D-053); D-046's one-customer key; a release rollback from backup.

### Embedded authorisation server, for comparison (same basis as the authoritative numbers)

| | Implementation | Hardening |
|---|---|---|
| Without cookies | about 69–100 | about 30–48 |
| With the later BFF step for cookies | about 75–110 | about 30–48 |

How that comparison is reached:

- **Implementation:** C3 is replaced by the server's wiring, which is 10–15 days: hashed store, reuse detection, Vault
  signing, JWKS. C12 shrinks to the issuer change. Adding the BFF step later costs 6–10 days.
- **Hardening:** key rotation and withdrawal drills and token attacks add about 3–5 days.
- **E's security read:** the items that are not about the session cookie (role separation, group IDs, SAML, LDAP, OIDC
  mix-up and logout, the machine audience, the audit) apply to an embedded server just as much. Only C3's session
  items (+2–3) are specific to this design.
- **Elapsed:** about 3–6 days more, on the critical path.

## 26. Questions (owner): answered 2026-12-21 09:45

| # | Question | Owner's answer (09:45) | Where it is applied |
|---|---|---|---|
| 1 | The browser: server-side sessions instead of an embedded authorisation server | **Yes**; the architecture is approved | sections 3, 7, 28 |
| 2 | Customer choice on the hosted service | **Deferred**, with the hosted service | M5 |
| 3 | LDAP library: Spring LDAP or UnboundID | **Compare both on real integration evidence** | proof 9 (28.6) |
| 4 | Entra group overage | **Application-assigned groups first; nested-group limits documented** | section 10; proof 7 |
| 5 | Okta group IDs: a claim or the API | **Prove on an authorised developer tenant before any API dependency** | proof 7 |
| 6 | Row-level security | **A separate future assessment** | future (28.1) |
| 7 | Dependency scanning | **GitHub dependency review plus a release SBOM, where free** | R1 hardening (28.4) |
| 8 | Group changes during a session | **An 8-hour privilege-removal delay is not acceptable by default** without more safeguards | 28.3 |
| 9 | OCSP / CRL checks | **Configurable** | C15 (28.2), off by default |
| 10 | Vendor support windows | **Deferred, disabled in the first release**; separation kept; support = diagnostic bundle + customer troubleshooting | 28.1; section 14 |
| 11 | Hashed session IDs | **Decided after the proof** | proof 4 (28.6) |
| 12 | LDAP DNs and SAML paths count as names | **Yes: LDAP DNs and mutable SAML group paths are never permanent authorisation identifiers** | sections 11, 12, 14 |

The questions as they were put, with the recommendations, are in revision 4 (`12d5195`).

## 27. Delivery proposal: milestones, capacity, elapsed time, the first customer

**Owner 2026-12-21 09:45: the first release is now R1 (section 28), which replaces M1 below.** M2–M4 stay on the
roadmap; M5 and vendor support access are deferred.

**Owner 2026-12-21 09:12:** server-side sessions are approved **in principle**; **implementation is not authorised**.
This section is the proposal for when it is. No security requirement is removed: every item of sections 7–16 is in
a milestone, and a milestone ships only with its own hardening.

### 27.1 The milestones, each usable on its own

| Milestone | What a customer can do when it ships | Contents | Person-days (section 25) | Depends on |
|---|---|---|---|---|
| **M1 Sessions with OIDC, on premises** | Sign in through Entra ID, Okta or any OIDC system with permanent group IDs; server-side sessions; machines on their own chain; role kinds and support windows (a guest of the customer's directory, by immutable ID); the sign-in audit. **Replaces today's sign-in.** | C1–C7 (on-premises parts), C11 OIDC forms, login page and windows, C12, C13 part; M1 hardening | **54–76** | the prerequisites (27.2) |
| **M2 Local accounts and break-glass** | People without a usable directory; the emergency administrator; the window's own local support account (section 14's default) | C9, C1 / C6 / C11 / C13 parts | **12–18** | M1 |
| **M3 LDAP / Active Directory** | Sign in against AD or another directory, group DNs resolved to permanent IDs | C8, C11 LDAP form, C13 part | **8–12** | C2 for the build, M1 for shipping |
| **M4 SAML 2.0** | AD FS and other SAML systems, SP entity ID and ACS per connection, login CSRF cookie | C10, C3 / C11 / C13 parts | **16–28** | C2 for the build, M1 for shipping; the restricted OpenSAML repository |
| **M5 Hosted service** | Several customers on one installation: the operator connection inside the one-key rule, the per-request host check, the customer choice on the login page | C1 / C3 / C6 / C11 parts; cross-customer suite | **5–8** | M1, and a hosted service, which does not exist: the app has no hosted mode and its setup refuses a second customer |

M1–M4 are version 1 (owner 2026-12-20 09:57: LDAP/AD, SAML and local accounts are version 1 picks). M5 waits for the
hosted service. The hosted-only requirements (E A4, E C4, question 2) cannot be met or exploited on an installation
with one customer and no operator connection; they ship before the first hosted customer, never after.

### 27.2 Prerequisites, before M1 starts

1. **The owner's yes to implement** (today: in principle only).
2. **D-053 clarified** (owner 2026-12-21 09:13): E's provenance work and the documented trust boundary for permanent
   group IDs. Section 14 builds on it; the group-ID rules change if it changes.
3. **1.4.1 released or decided** (D-046): M1's one-key index is the lasting form of its guards.
4. **The app's role list with kinds signed off** (section 14, E A3), before C6 starts.
5. **Entra ID and Okta developer tenants** for M1's interoperability and question 5 (Okta group IDs). Free tiers are
   expected but not verified; anything paid goes to the owner.
6. **The owner's answers that change M1:** questions 4, 5, 8, 10, 11 and 12. Questions 2 and 6 are not needed for
   M1.
7. **Laptop time:** the load test (owner 09:13, item 4) runs on the same laptop's CPU and GPU. Its long runs are
   booked overnight in `MERGE-SLOT.md`, or the elapsed days below grow by the hours they hold.

Before the first customer goes live, also: the penetration test (backlog; external is the owner's call) and the
install guide's sign-in steps proven on a clean machine (M1 hardening).

### 27.3 Real capacity

- **Five sessions.** A, C, D and E work in platform-core; B works in the app. Each does one thing at a time.
- **Ownership:** A owns the identity sign-in modules. Others build in them only when the design chat assigns it, as D
  did for the SAML and LDAP test sign-ins.
- **Looks:** A ↔ C and D ↔ E; E also verifies every security piece independently. A look comes back the same day, but
  each pull request on the critical path costs 0.5–1 day of turnaround and rework.
- **The laptop:** one heavy local job at a time (`MERGE-SLOT.md`, CPU and GPU). Sessions run only their changed
  modules' tests locally (5–25 minutes for the identity modules); the full verify runs on GitHub. With four sessions
  building identity modules at once, waiting for the slot adds about 10 %.
- **Other work does not stop:** the owner's 09:13 priorities (D-053 clarification, release readiness, the app's
  integration preparation, installation validation, performance measurements) and each session's 1.5.0 / 1.6.0
  modules. So two cases are planned:
  - **Focused:** sign-in is the main work, about 80 % of A, C, D and E, and of B while M1's app work runs;
  - **Shared:** about 50 % of each.

### 27.4 Who builds what (focused case), and the critical path

| Session | M1 work, in order | Person-days | Then |
|---|---|---|---|
| **A** | C2 interface; C3 browser session; the support-window part of C6; its share of C13 | 11–16 | M2 (C9 local accounts, emergency administrator) |
| **C** | C1 schema; C4 OIDC; the grant-store part of C6 (role kinds, refusals, ID form) | 11–15 | M1 hardening: several instances, clean install |
| **E** | C7 audit; the platform helper of C5; then the negative suite, written against each piece as it lands | 5–7, then 6–8 | M4's negative tests; independent verification throughout |
| **D** | M3 (C8 LDAP), from the day C2 lands; then M1's Entra and Okta interoperability | 5–7, then 2–3 | M4 (C10 SAML) |
| **B** | C5 app routes; C11 OIDC forms, login page and windows; C12 frontend, from the day C3's `/api/session` and C4's connection model are fixed (about day 5) | 9–12 | C11 parts for M2–M4 |

E builds C7, so D looks at it, and E's independent verification of C7 is replaced by C's.

**M1's critical path** is A's lane (C2 → C3 → windows), with B's lane close behind:

| Step | Elapsed working days, focused |
|---|---|
| A's lane, 11–16 person-days at 80 % | 14–20 |
| Looks and rework on its three pull requests | 2–3 |
| Waiting for the laptop slot | 1–2 |
| **M1 code complete** | **17–25** |
| M1 hardening still open at that point (much of the negative suite and the interoperability run alongside), shared by A, C, D and E | 4–6 |
| Fix and re-verify round (E) | 2–3 |
| **M1 shippable** | **23–34** |

B's lane ends at about day 17–22 (start about day 5, 9–12 person-days at 80 %, looks): close to A's. **If B stays at
about 50 % because of the app's other work, B's lane ends at about day 24–31 and becomes the critical path: M1
shippable at about 28–37.** B's time during M1 is the first thing to protect.

### 27.5 Elapsed working days per milestone

| Milestone | Focused | Shared | How |
|---|---|---|---|
| M1 | **23–34** (28–37 with B at 50 %) | **35–53** | critical path above; shared = A's lane at 50 % (22–32), looks 3–4, slot 1–2, the remaining hardening 6–10 and the fix round 3–5 |
| M3 LDAP | ready with M1 | ready with M1 | D builds it from about day 3 (6–9 elapsed plus looks, done about day 11–15); its hardening after M1's interoperability |
| M2 local accounts | about day 32–47 | about day 50–73 | A, 11–16 person-days, from M1 code complete, plus looks; B's screens alongside. Started by C instead (free about 3 days earlier), it ends about 3 days sooner |
| M4 SAML | about day 30–44 | about day 46–67 | D after LDAP and M1's interoperability: 10–16 elapsed plus looks; then its hardening with E (6–11 person-days) |
| **Version 1 sign-in (M1–M4)** | **about 32–47** | **about 50–73** | M2 or M4 is last; they end about together |
| M5 hosted | 7–11 after it is asked for | 11–17 | one session, 5–8 person-days, plus a look |

### 27.6 The minimum for the first commercial customer

**The first customer is on premises:** the app has no hosted mode, and its setup refuses a second customer. So:

- **Always:** M1 with its hardening, and the prerequisites of 27.2, including the penetration test before go-live.
- **Plus the customer's own login system**, if it does not speak OIDC with permanent group IDs: M3 for AD or LDAP
  (ready with M1, about 23–34 working days in all, focused), or M4 for SAML only (about 30–44).
- **Not needed for the first customer:**
  - M5: no hosted service;
  - M2, when the customer has a directory. A broken login connection is recovered on the server with the setup
    command that exists today (`setup identity rollback-login-connection`). Vendor support uses a guest window under
    section 14's rules. M2 is still version 1 and follows M1.
- **Nothing in M1 is optional for the first customer:** role separation, support windows, the audit, permanent group
  IDs, the machine chain and every revision-4 item for an installation with one customer are in it.

**Recommendation:** ask the first customer now which login system they use. If it is Entra ID, Okta, or AD FS with
OIDC, the minimum is M1: about 23–34 working days (focused, 28–37 if B stays at about 50 %) after the owner's yes and
the prerequisites; about 35–53 if every session is shared. If it is AD over LDAP only, M3 adds nothing to the elapsed
time. If it is SAML only, plan for about 30–44 (focused).

## 28. The minimum on-premises OIDC release (R1), owner 2026-12-21 09:45

**Owner 09:45:** the architecture is approved: native connectors, server-side sessions in the existing PostgreSQL,
separate machine authentication, reusing Spring Security and Spring Session JDBC, no hub, no extra database or server.
**The full 95–142 is not approved, and no implementation is authorised.** This section is the smallest independently
usable enterprise release, with its security kept. It replaces M1 of section 27 as the first release; M2–M5 stay on
the roadmap, and none of them blocks a ready customer.

### 28.1 What R1 is: mandatory, optional and future

| | What | Where |
|---|---|---|
| **Mandatory in R1** | Server-side sessions through OIDC (Authorization Code + PKCE + `nonce`) with Entra ID, Okta or any OIDC system that sends permanent group IDs; the cookie, CSRF, fixation, idle and absolute limits, the per-request validity check (section 7); the machine chain kept on its own routes and the public sign-in chain (section 9); D-046's one-customer key; role kinds failing closed, the ID form checked at test sign-in, write time and admission, grants per connection (section 14); **the privileged-user safeguards of 28.3**; the sign-in audit (section 15); certificate revocation as a setting (owner: configurable); the hardening of 28.4 | 28.2 |
| **Disabled in R1, architecture kept** | **Vendor support windows, temporary vendor accounts, remote vendor access.** No role of vendor kind can be granted, and admission gives a vendor role to nobody: no customer-controlled identity can become a vendor identity, and no hidden account or back door ships. **Support is the diagnostic bundle** (`DiagnosticBundles`, already built) **plus troubleshooting the customer controls.** | section 14's rules stay; windows come later |
| **Optional in R1, per installation** | OIDC back-channel logout where the customer's system offers it (proof first); the refresh-based group re-check (28.3 option a); hashed session IDs, if proof 4 shows Spring's own extension points can do it | 28.3, 28.6 |
| **Future (roadmap, not in R1)** | M2 local accounts and break-glass; M3 LDAP / AD; M4 SAML; vendor support access; M5 hosted (owner: deferred until a hosted product needs it; today's tenant isolation stays as is); row-level security (a separate future assessment); Microsoft Graph for group overage; passkeys; SCIM; the air-gapped install proof | sections 12, 13, 11, 14, 16 |
| **Not built at all** | migration layers or a second sign-in mode (owner 01:36); custom replacements of Spring Security or Spring Session JDBC: no forked or copied session repository, no own session index | 28.2 |

### 28.2 What engineering remains after reuse

| # | Component | What Spring, the JDK and platform-core already give | What we write | Days |
|---|---|---|---|---|
| C1 | Schema | Spring Session JDBC's PostgreSQL table script (copied into our schema step, `initialize-schema=never`); the identity schema step, `SchemaCheck`, 1.4.1's guards | the session tables in the identity schema step; a stable connection ID; grants per connection; the one-key index on the normalised issuer; the audit table, its trigger and purge function | 3–4 |
| C2 | Identity from OIDC | `OidcUser`, `Authentication`; today's `AuthenticatedIdentity` and admission | the mapping from the verified ID token to `AuthenticatedIdentity` and the person ID `(connection, subject)`; `IDN_LOGIN_*` codes. The full provider interface comes with M2–M4 | 1–2 |
| C3 | Browser session | `spring-session-jdbc` (repository, purge), `DefaultCookieSerializer` (`__Host-` name, `SameSite=Lax`), session fixation protection, `HttpSessionCsrfTokenRepository` (token in the session), security headers, `maxInactiveInterval`, revocation by principal (`FindByIndexNameSessionRepository`), Spring Security's Jackson modules for JSON attributes | the browser chain's configuration; the idle time from person actions; the absolute limit; the per-request validity check with its short cache; the `Origin` / `Referer` filter; pre-login limits; the JSON allow-list (proof 3); the session IDs hashed at rest by four queries, pinned by a test against Spring's (proof 4) | 5–7 |
| C4 | OIDC | `oauth2Login`, PKCE, `nonce`, ID token checks against the JWKS, `private_key_jwt`, RP-initiated logout | a `ClientRegistrationRepository` over the connections with a cache; the JWKS fetched through `platform-outbound`; the callback bound to the connection stored with `state` and the RFC 9207 `iss` check, one filter before Spring's (**required: Spring 7.2 lacks both**, proof 1); the token request through `platform-outbound` too; `NullRequestCache`; a clear refusal for an unknown or switched-off connection; no stored access token; our small principal with the ID token sealed for logout | 4–6 |
| C5 | Machine chain | the resource server, `securityMatcher`, today's `PushCaller` and bindings | the audience-is-not-a-web-client check at activation; ID tokens refused; the public chain; deny-by-default; the bearer refusal on browser routes, one small filter (proof 5); the machine chain kept `STATELESS`; chain order tested as a security property, with the route-list test in the platform module and each app running it on its own routes | 3–4 |
| C6 | Role separation | `EntityRoleCatalog`, the grant stores, C's D-053 fix | role kinds with start-up refusal; vendor kinds never grantable and never admitted; the ID form per connection at write time and admission | 2–3 |
| C7 | Audit | `ReferenceId`, the model-governance triggers and purge, the erase log's chain, `platform-syslog` | the events and port, the chained insert, the copy and chain head outside, the source address from the trusted proxy | 4–5 |
| C11 | The app's screens | today's draft → test → activate → rollback connection screens | the login page; the OIDC fields on the connection screens; role kinds shown | 3–5 |
| C12 | The app's frontend | the API client | `auth.ts`'s token code removed; cookie and CSRF from `/api/session` | 2–3 |
| C13 | Guides | the existing guides | the sign-in section of the install guide | 1 |
| C14 | Privileged-user safeguards (28.3) | `max_age` / `prompt=login` and `auth_time` in Spring's OIDC client | a short session limit for privileged roles; fresh sign-in for privileged actions; the app marks its privileged actions | 2–3 |
| C15 | Certificate revocation setting | the JDK's `PKIXRevocationChecker` | the setting in `platform-outbound`, off by default | 1–2 |
| | **R1 implementation** | | | **31–45** |

### 28.3 Group changes for privileged users (owner: an 8-hour removal delay is not acceptable by default)

A group change made in the customer's directory reaches the app only when it receives a new token. **Privileged**
means a customer-admin-kind role, and any entity role the app's catalogue marks privileged (new `privileged` flag).

| Safeguard | Removal delay it gives | Cost | R1 |
|---|---|---|---|
| (b) **Short absolute limit for privileged sessions:** 60 minutes by default (setting 15–120). A new sign-in is often silent while the customer's own session is alive, and it brings the current groups | ≤ 60 min for anything a privileged role can see | 0.5–1 | **mandatory** |
| (c) **Fresh sign-in for privileged actions:** grant, connection, setting and role changes need a sign-in within the last 10 minutes (`max_age`, `auth_time` checked); the session ID and CSRF token are renewed after it | **none** for privileged actions: the fresh token carries the current groups | 1–1.5 (+ the app marks its actions, 0.5) | **mandatory** |
| (e) IT's "sign this person out" and "disable in the app" | immediate | in C3 | **mandatory** |
| (a) Re-check through the refresh token every 15 minutes (the customer's refresh token kept sealed; `offline_access`) | ≤ 15 min | 2–3, + 1 hardening | optional |
| (d) Event-driven: OIDC back-channel logout where offered (scoped to the connection, `jti`; section 8); Shared Signals / CAEP later | at once, where offered | 1–2 + interoperability per provider; support per provider not verified | optional, after proof |
| Ordinary (non-privileged) roles | the customer's absolute limit, 8 h by default, 1–12 h | – | unchanged |

**Recommendation:** (b) + (c) + (e) in R1, 2–3 days (C14), plus 1 day of tests. Under (c), a privileged person removed
from a group can no longer act with that role, because the action itself requires a new token. Under (b), what they
can still see goes within 60 minutes. Propagation inside the customer's directory (how fast a removal reaches newly
issued tokens) is the customer's system and is not verified here.

### 28.4 Effort: R1 against M1, and what deferring saved

| | Implementation | Hardening | Total |
|---|---|---|---|
| M1 of section 27 (before 09:45) | 37–51 | 17–25 | 54–76 |
| **R1 (this section)** | **31–45** | **15–22** | **46–67** |

**Where the difference comes from:**

| Change | Implementation | Hardening |
|---|---|---|
| **Vendor support access deferred** (windows, approvals, renewal of the session on opening, their screens) | −4 to −6 | −1 (window tests) |
| Custom Spring session pieces not built: the hashed-ID wrapper (decided after proof 4) and own session index rows | −3 | – |
| OIDC back-channel logout made optional; the provider interface kept thin until M2–M4 | −2 | – |
| The air-gapped install proof moved to the future (owner 2026-12-20: air-gapped is later) | – | −2 to −3 |
| **Added:** privileged-user safeguards (C14) and certificate revocation setting (C15) | +3 to +5 | +1 |
| **Net** | **−6** | **−2 to −3** |

**Across the roadmap, deferring saves:** vendor support access 6–9 person-days (the R1 parts above plus M2's local
support account and its tests), and the hosted service 5–8 (M5). Neither is lost: section 14's architecture stays, and
both are built when asked for.

**R1 hardening (15–22):** negative security suite incl. the privileged safeguards 6–8; Entra ID and Okta
interoperability 2–3; several instances, failover, session table load 3–5; clean install and release rollback 1–2;
threat model review by an independent session 2–3; dependency review and SBOM (free, owner 09:45) 1.
**Not included:** the penetration test before go-live (the owner's call), the proofs (28.6), the owner's review time.

### 28.5 Elapsed working days at real capacity

The owner's 09:45 note: sign-in must not take all capacity. D-053, the security release and the app's integration,
installation and recovery checks, performance, detection and redaction come first. So **shared (about 50 %) is the
planning case**, and focused is shown only for comparison.

| Session | R1 work | Person-days |
|---|---|---|
| A | C2, C3, the platform part of C14 | 7–11 |
| C | C1, C4, C15 (in its own `platform-outbound`) | 8–12 |
| D | C6; then the Entra ID and Okta interoperability | 2–3, then 2–3 |
| E | C7, the platform helper of C5, the negative suite, independent verification (C verifies C7) | 5–6, then 6–8 |
| B | C5's routes, C11, C12, the app part of C14, from about day 4 | 8–11 |

| Step | Shared (≈ 50 %) | Focused (≈ 80 %) |
|---|---|---|
| Longest lane (B: start about day 4, then 8–11 person-days) | 20–26 | 14–18 |
| Looks and rework | 3–4 | 2–3 |
| Waiting for the laptop slot | 1 | 1 |
| **R1 code complete** | **24–31** | **17–22** |
| Remaining hardening (much runs alongside), and the fix and re-verify round | 6–8 | 4–5 |
| **R1 shippable** | **about 30–39** | **about 21–27** |

The days count from the owner's yes after the proofs (28.6) and the prerequisites of section 27.2: D-053
clarified, 1.4.1 decided, the app's role list signed off, and authorised Entra ID and Okta developer tenants.

### 28.6 The nine time-boxed proofs (owner 09:45: authorised; estimate first; never grown into the implementation)

**Rules:** each proof runs on its own isolated branch (`p1/<session>-proof-<n>`), with throwaway containers only. No
shared database, no frozen functionality, no release branch, no merge. A proof stops at its time box and reports one
of three outcomes, with evidence: **proven**, **not proven** (the owner decides), or **killed** (a kill criterion was
hit). Proof code is kept on its branch as a reference, never merged. **Proofs never run ahead of** D-053, the release
or the installation work. They take capacity only when those leave it free.

| # | Proof | Who | Time box (person-days) | "Proven" means | Kill criteria |
|---|---|---|---|---|---|
| 1 | OIDC code + PKCE, server-side login | A | 2 | `oauth2Login` in Boot 4.2 / Spring Security 7.2 with PKCE S256 and `nonce` against `MockIssuer`; registrations read from a database-backed repository; JWKS fetched through `platform-outbound`; the session is made only after the callback; the callback refused on another connection | Spring's login or code-exchange filters must be replaced or copied |
| 2 | Spring Session JDBC on the existing PostgreSQL | C | 1.5 | Boot's session-jdbc with tables made by our schema step (`initialize-schema=never`), a DML-only runtime user, two app instances sharing sessions, the purge running on one instance at a time | it needs DDL rights at runtime, another data store, or sticky routing |
| 3 | Secure session serialisation | A | 1.5 | attributes stored as JSON through Spring Security's Jackson support, our principal only, an allow-list of types; a crafted row with another type is refused; no Java serialisation anywhere in the table | Java serialisation can't be switched off without forking Spring Session |
| 4 | Session IDs protected at rest (feasibility) | A | 1.5 | the table holds only a SHA-256 of the session ID, through Spring Session's supported extension points | it needs a copied or forked repository: then R1 keeps plain IDs behind the DML-only user and short limits, and the owner decides (his answer: decided after this proof) |
| 5 | Browser vs machine separation | E | 1.5 | three chains (browser, machine, public sign-in); deny-by-default incl. the actuator; a bearer token refused on browser routes, a cookie on machine routes, an ID token on the machine chain; a test that lists every handler mapping | the split can't be expressed with `securityMatcher` and needs custom dispatch |
| 6 | Revocation across instances | C | 1.5 | two instances: revoke by person (Spring's principal index) and the per-request validity check refuse the next request on the other instance, within the cache time (≤ 30 s) | it needs sticky routing, a message bus, or a custom repository |
| 7 | Permanent group IDs for Entra ID and Okta | D | 2.5 | on authorised free developer tenants: Entra sends group object IDs for application-assigned groups (overage behaviour and nested-group limits written down); Okta sends group IDs in a claim, or it is shown that it can't | no authorised free tenant (then it waits; nothing is bought), or Okta needs an API call per sign-in: reported, no API dependency without the owner |
| 8 | Per-provider group-ID provenance | E | 2 | per provider: how the app knows a value is a permanent ID the provider assigned (the declared form, the test sign-in's evidence, the provider's documentation), and the trust boundary: what the app can and can't enforce. **Runs inside or after E's D-053 clarification, never ahead of it** | the app can't tell IDs from names for a provider: that provider is refused, and the owner is told |
| 9 | LDAP permanent group-ID resolution | D | 2 | Samba AD and OpenLDAP in throwaway containers: group DNs resolved to `objectGUID` / `objectSid` / `entryUUID` in one search; a renamed group keeps its grant; an unresolvable DN grants nothing; **UnboundID and Spring LDAP compared on the same tests** (TLS, pooling, timeouts), per the owner's answer | resolution needs more than read rights, or one search per group that can't be bounded |
| | **All nine** | | **16** | | |

**Order:** 2, 3 and 1 first (they decide sessions and OIDC); then 5, 6 and 4; then 7, 9 and 8 after D-053's
clarification. **Elapsed:** about 6–9 working days with A, C, D and E at the shared rate, sooner where a session is
free. Each proof reports on its own; the set is posted to the design chat before anyone starts.

### 28.7 Proof results so far (A's proofs 3, 1 and 4 accepted at 10:37; E's proof 5 added for C5)

Each proof's code stays on its branch as a reference and is never merged. **No build follows from a proof:** R1's
implementation is still not approved.

| # | Outcome | Branch, commit | What it settles | What R1 must add (inside the ranges of 28.2) |
|---|---|---|---|---|
| 3 | **Proven**, 6/6 | `p1/A-proof-3` `6ed06df` | Session attributes are JSON through Spring Security's Jackson modules with our principal on the allow-list, set by `JdbcIndexedSessionRepository.setConversionService`. A row naming another class, or a gadget class at an untyped place, is refused and never instantiated. Java-serialised bytes are refused before parsing | Principals hold plain lists: the allow-list also refuses JDK-internal collections (`List.of`). One round-trip test per principal type. Renaming a principal class makes stored sessions unreadable (people sign in again): a release-note item |
| 1 | **Proven**, 7/7 | `p1/A-proof-1` `073e9f6` | Spring's own `oauth2Login` does PKCE S256, `nonce` and `state` with registrations read from the database when used. The JWKS and the token request both go through `Outbound`. The pre-login session holds only the OIDC request; sign-in gives a new session ID. Wrong nonce, another key and another browser are refused. Nothing of Spring's is copied or replaced | **Spring 7.2 alone accepts a callback on another connection's path** (it exchanges the code at the connection stored with `state` and signs in; seen) and has no `iss` check. The `CallbackConnectionCheck` filter is therefore required (section 10, E C2), with the stored request removed on refusal. Also `NullRequestCache` (else a saved request sits in the pre-login session), a refusal page and code for an unknown or switched-off connection (Spring answers 500), and an authorized-client repository that keeps no access token |
| 4 | **Proven**, 5/5 | `p1/A-proof-4` `87d6fab` | Only `sha256(id)` is stored, through one `SessionRepositoryCustomizer` bean setting four of the repository's queries; list-by-person and purge keep Spring's own. The cookie is never rewritten. The stored value used as a cookie opens nothing. Sign-in and revocation by person work. The owner's question on session IDs is answered: **hashed, no fork** | `SESSION_ID VARCHAR(64)` in our schema step. A test pins the four queries against Spring's default constants on every Spring Session upgrade. The ID generator never produces 64 lowercase hex (UUID does not) |
| 5 (E) | **Proven**, 10/10 | `p1/E-proof-5` `28db79f` | Four chains by `securityMatcher` and `@Order` only: public sign-in, machine (bearer, stateless; ID tokens and tokens for the web client refused), browser (session only, CSRF), the rest denied (the actuator too, health alone open). Every crossing and path trick is refused. A test lists every handler mapping and checks its chain | Chain order is a security property (`/api/**` also matches `/api/machine/**`): the route-list test goes into the module. The bearer refusal beside a valid session is our one small filter. The machine chain stays `STATELESS`. All inside C5's 3–4 days |

No code, schema, version or library was added for this note.
