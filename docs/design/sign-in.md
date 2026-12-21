# Native sign-in: OIDC, SAML 2.0, LDAP / Active Directory and local accounts in the app

**Status: PROPOSAL, revision 3. The owner's approval is needed; nothing is implemented before his yes.**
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
| **Effort, implementation** | **57–85 person-days** (section 25) | about **60–89** without cookies, **66–99** with the BFF step that sessions give from the start |
| **Effort, hardening** | **25–40** | about **28–45** (key rotation and withdrawal drills, token attacks) |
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
- **CSRF:**
  - Spring Security's CSRF token on every state-changing call, in a header the SPA sends (`csrf().spa()`).
  - `SameSite=Lax` already keeps the cookie off cross-site POSTs.
  - The `Origin` header must be the app's own on state-changing calls.
  - GET calls change nothing (a rule the app already follows; checked by test).
- **Fixation:** a new session ID at sign-in (Spring Security's default, kept). The pre-login session holds nothing but
  the OIDC request.
- **Expiry:**
  - Idle: 30 minutes, which is Spring Session's `maxInactiveInterval`.
  - Absolute: 8 hours, added by platform-core: the sign-in time is a session attribute, checked on every request, and
    the session is deleted when it is older.
  - The customer sets both within platform limits (idle 5–60 minutes, absolute 1–12 hours).
  - The SPA learns the remaining time from `/api/session` and warns before the idle end.
- **Revocation:** sessions are indexed by person, connection and customer (Spring Session's indexed repository; the
  JDBC version's index columns are not verified). "Sign this person out", "disable account", a connection deactivated
  and a customer suspended each delete the matching rows. It takes effect at the next request.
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
  3. Then the person is sent on to the customer's system: OIDC RP-initiated logout (`id_token_hint` kept on the
     server for this only), or SAML single logout when the IdP supports it (`Saml2LogoutConfigurer`, verified).
  4. LDAP and local accounts end in the app.
- **Back-channel logout:** when the customer's OIDC system supports it (Okta and Entra differ; not verified per
  system), its logout token ends the matching sessions here (`OidcBackChannelLogoutFilter`, verified in the 7.2.0 jar).
  The token is checked like an ID token: signature, issuer, audience and `events`.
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
- **Route lists are code in the app**, with a test that every controller sits on exactly one chain.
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
- **Client authentication:** a client secret by secret reference (`SecretResolver`, never logged), or `private_key_jwt`
  with a key kept like the integrations' client certificates (sealed with `ValueCipher`, `IntegrationCredentials`'
  CURRENT / NEXT pattern). Entra prefers certificates; Okta takes both (not verified per tenant setting).
- **Groups:** from the ID token or userinfo claim configured per connection, as immutable IDs (section 14).
  - **Entra** emits group object IDs by default (Microsoft's documentation; not verified on a tenant here). More than
    200 groups gives an overage link instead (question 4).
  - **Okta's** default `groups` claim gives names (not verified). An Okta connection must still deliver permanent
    group IDs (section 14): through a claim that carries the IDs, or by reading the person's group IDs from Okta's API
    at sign-in (question 5).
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
  - **Statements:** issuer, audience (our SP entity ID), recipient and destination (our ACS address),
    `NotBefore` / `NotOnOrAfter`, within 60 s of clock skew.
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
  attribute, as immutable IDs where the IdP offers them (AD FS: the group SID).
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
- **Groups:**
  - AD `memberOf`, or a group search.
  - Nested groups only when configured (`1.2.840.113556.1.4.1941`).
  - Kept as immutable IDs (`objectGUID`, or `objectSid` for AD).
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
    that session.

## 14. Role separation and vendor support access

**Three kinds of role, kept apart in the role catalogue** (`EntityRoleCatalog` gains a kind per role):

| Kind | Who holds it | Granted by | Never |
|---|---|---|---|
| **Entity roles** (the app's, per entity: reviewer, approver, …) | the customer's people | the customer's IT, on the IT Admin screen or by the setup file | across customers |
| **Customer admin roles** (customer-level: IT administration of sign-in, entities, settings; P028's platform-wide grants, `entity_id` `*`) | the customer's IT people | the customer's IT and the setup file | a vendor or operator power |
| **Vendor roles** (vendor support; on the hosted service, the platform operator) | our staff | **never the customer's IT for itself**: on the hosted service only through the operator's own connection and the setup step; on premises only through a support window the customer opens (below) | through a customer's connection by group name |

**How it is enforced** (each is a check in code, with a negative test):

1. **The grant screens and the setup file** refuse a vendor role for any group of a customer connection
   (`IDN_ROLE_KIND_REFUSED`). The refusal sits in platform-core's grant stores, below every screen, so no app path can
   skip it.
2. **Admission** gives vendor roles only to:
   - a person of the installation's **operator connection** (hosted), a connection that belongs to no customer;
   - or a person named in an open **support window** (on premises).
3. **Permanent group IDs are mandatory, for every role kind** (owner 2026-12-21 00:32, D-053). No group name ever
   grants anything:
   - a grant stores only the provider's permanent group ID (Entra object ID, Okta group ID, AD `objectGUID` or SID,
     LDAP `entryUUID`, a SAML attribute carrying one of these). The name is shown beside it, for people only;
   - each connection declares the ID form it expects (GUID, SID, Okta ID). The test sign-in refuses a connection
     whose groups don't have that form (`IDN_TEST_GROUP_IDS_MISSING`, new), so a connection that sends only names
     can't be activated. There is no fallback to names;
   - no conversion of old name grants (owner 01:36): they grant nothing, and IT maps the IDs at set-up. The
     platform-core part is C's D-053 fix (a grant stored as `id:<ID>`, matched only as an ID), which this design
     builds on.
4. **Roles are read per request from the database** (the session holds groups, not roles), so a revoked grant counts
   at the next request.
5. **D-046's lesson:** a platform or vendor role is never derived from a group name that two connections could share.
   The operator connection is a different connection with its own key.

**Vendor support access on premises:**

- **Off by default.** No vendor account, password, key or back door ships in the product. None is created by the
  setup command.
- **The customer's IT opens a window** on the IT Admin screen. That needs a customer admin role with MFA. It
  states:
  - who: a named person, who signs in through the customer's own connection (a guest account in their directory) or
    a time-limited local account created for the window;
  - how long: at most 72 hours, renewable (question 10);
  - what scope: by default diagnostics and settings only, no documents; documents only per entity, ticked by IT;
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
  - nothing in a fresh installation can sign in as the vendor.

## 15. The sign-in audit (D-048)

**Events** (one per occurrence):

- sign-in succeeded or refused (with the `IDN_LOGIN_*` code);
- MFA passed or refused;
- signed out;
- session expired or revoked (with who revoked it);
- lock-out;
- recovery started or finished;
- a grant or role change, and a connection drafted, tested, activated, rolled back or discarded;
- a support window opened, changed or closed;
- the emergency administrator enabled, used or ended.

**Fields:**

- the time (UTC) and the reference ID (`ReferenceId`, the request's `X-Request-Id`);
- the customer's tenant ID, and the entity when there is one;
- the connection ID and provider type;
- the **immutable person ID** `(connection, subject)`;
- the effective roles at the event;
- the outcome code;
- the source address.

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
- kept for the customer's retention, 400 days by default.

**Where it lives:**

- **platform-core** defines the events and the record (`SignInEvent`, `SignInAudit` port), emits them from the
  providers, the session wiring, the grant stores and the support windows, and offers an insert-only table
  `idn_signin_audit`.
- **The app** wires the port into its own audit if that is already insert-only and chained (the first app's audit
  store is not verified here), else uses the platform table. Either way, its audit screen shows them.

## 16. Tenant isolation at every layer, and role changes during a live session

**The rule:** every layer that holds or serves a customer's data checks the customer itself, from the session or the
machine token, and a gap in one layer is caught by the next. D-046 is the worked example: one lookup was the only wall.

| Layer | Rule | Today / to do |
|---|---|---|
| Sign-in | **One login connection, one customer.** The connection key (provider type, issuer / entity ID / LDAP URL, audience) is unique per product across customers: a partial unique index over ACTIVE rows on a stored **normalised** issuer (scheme and host lower case, default port dropped, trailing slash ignored, path case kept; E's D-046 test 12). Every lookup refuses a key that two customers match | 1.4.1 (C's #141) refuses shared keys in the lookups, in the same statement, and at activation under a lock; the index is the lasting form (identity schema, phase 1) |
| Session | The customer is set from the connection, never from the login page's choice or a request parameter | new |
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
| Person disabled in the app, connection deactivated, customer suspended, licence slot removed | next request: matching sessions deleted |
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
  - a state-changing call without CSRF, with a wrong `Origin`, or cross-site.
- **OIDC:** a wrong `state` or `nonce`; a code without its verifier; a redirect URI one character off; an ID token from
  another issuer or audience; `alg=none`.
- **SAML:**
  - an unsigned assertion, signature wrapping, a replay on a second instance;
  - an IdP-initiated response, an expired `NotOnOrAfter`, an assertion for another SP;
  - XXE, SHA-1.
- **LDAP:** filter injection (`*)(uid=*`), an empty password, special characters in a DN, a certificate for another
  host.
- **Local accounts:** lock-out, a reused TOTP code, a reused recovery link, enumeration by timing or message.
- **Role separation and support windows:** the section 14 list.
- **Audit:**
  - no secret in any audit row, checked by scanning rows for the test passwords and tokens;
  - UPDATE and DELETE refused;
  - a broken chain detected.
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

## 24. What goes in platform-core and what in the app

**platform-core** (new modules, product-neutral, package `com.documentplatform.identity.login`):

| Module | What |
|---|---|
| `platform-identity-login` | `SignInProvider` and outcomes; the person ID; local accounts (Argon2id / PBKDF2, policy, blocklist, TOTP, recovery); the LDAP provider; role kinds and their checks; support windows; `SignInEvent` / `SignInAudit`; `IDN_LOGIN_*` codes |
| `platform-identity-login-saml` | the SAML provider, database request store, replay cache, algorithm allow-list. Separate so only SAML apps need the Shibboleth repository |
| `platform-identity-login-spring` | the browser chain (session, CSRF, fixation, headers), Spring Session JDBC with hashed IDs, absolute limit and index-based revocation, `oauth2Login` registrations from the database, logout (RP-initiated, back-channel, SAML), a helper for the machine chain's route split, `platform.identity.login.*` settings |
| `platform-identity-jdbc` (new schema version) | the one-customer key on the normalised issuer, connections per type, session tables, SAML request and replay tables, local accounts, support windows, the insert-only audit table |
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
| C1 | Identity schema version: one-customer key, connections per type, sessions, SAML request / replay, local accounts, support windows, audit table | platform | identity-jdbc, the schema step, `SchemaCheck`, 1.4.1's guards | yes | 4–6 |
| C2 | Provider interface, outcomes, person ID, codes | platform | `AuthenticatedIdentity`, admission (`EntityMembershipResolver`, `PlatformGroupAuthorization`) | yes | 2–3 |
| C3 | Browser session: chain, Spring Session JDBC, hashed IDs, absolute limit, revocation by index, CSRF, fixation, headers | platform | Spring Security, Spring Session (Boot-managed) | yes | 6–9 |
| C4 | OIDC on the server: registrations from the database, PKCE + `nonce`, secret or `private_key_jwt`, RP-initiated and back-channel logout | platform | `OidcTestSignIn`, `IssuerFetch`, platform-outbound, `IntegrationCredentials`' key pattern, `MockIssuer` | yes | 4–6 |
| C5 | Machine chain on its own routes; bearer refused on browser routes | app, platform helper | today's resource server chain, `PushCaller`, `RequiredAudienceValidator`, bindings | yes | 2–3 |
| C6 | Role separation: role kinds, refusals in the grant stores, the ID form per connection checked at the test sign-in, support windows | platform, app | `EntityRoleCatalog`, `GrantHistory`, the grant stores, `PlatformGroupAuthorization`, C's D-053 fix (`id:` grants) | yes | 4–6 |
| C7 | Sign-in audit (D-048): events, port, insert-only chained table | platform | `ReferenceId`, the model-governance triggers, the erase log's chain | yes | 3–4 |
| C8 | LDAP / AD provider | platform | D's `LdapTestSignIn`, the private CA setting | yes (approved 21:14) | 4–6 |
| C9 | Local accounts, TOTP, recovery, emergency administrator (platform part) | platform | `ValueCipher`, platform-notifications for links, Bouncy Castle | yes (approved 21:14) | 7–10 |
| C10 | SAML provider, separate module, repository filter, request store, replay cache, metadata refresh | platform | D's `SamlTestSignIn`, Spring Security SAML | yes (approved 21:14) | 7–11 |
| C11 | The app's screens: login page, IT Admin forms per type, local accounts, support windows | app | today's draft → test → activate → rollback screens | yes | 9–14 |
| C12 | The app's frontend: `auth.ts`'s token code removed, cookie + CSRF | app | today's API client | yes | 2–3 |
| C13 | Guides and design updates | both | the existing guides | yes | 3–4 |
| | **Mandatory implementation** | | | | **57–85** |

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
| Negative security suite (section 20) incl. role separation, audit and isolation attacks | 8–12 |
| Interoperability: Entra ID, Okta, AD FS / another SAML IdP, Active Directory, OpenLDAP | 5–8 |
| Several instances, failover, session table load, key service down | 3–5 |
| SAML certificate and SP key rotation drill | 1–2 |
| Clean install from scratch, and a release rollback (previous version + database backup) | 1–2 |
| Air-gapped install proof | 2–3 |
| Threat model review by an independent session, fixes | 3–5 |
| Supply chain: repository filter proof, SBOM, dependency check, OpenSAML licence review | 2–3 |
| **Total** | **25–40** |

**Altogether: 82–125 person-days** (implementation 57–85, hardening 25–40).

### Phases, each shippable

| Phase | What ships | Components | Implementation | Hardening |
|---|---|---|---|---|
| **1. Sessions with OIDC** | Server-side sessions with OIDC (Entra, Okta), machines on their own chain, role separation, audit; replaces today's sign-in | C1–C7, the OIDC part of C11, C12, C13 part | 32–48 | 14–22 |
| **2. LDAP / AD and local accounts** | directories, local accounts with MFA, emergency administrator, local support accounts for windows | C8, C9, C11 part, C13 part | 15–22 | 6–10 |
| **3. SAML** | SAML customers (AD FS and others) | C10, C11 part, C13 part | 10–15 | 5–8 |

### Elapsed days with our five sessions

Phases 2 and 3 depend only on C2 (the interface), so they run in parallel with phase 1 on their own sessions:

- one session on C1–C3;
- one on C4–C7;
- one on SAML;
- one on LDAP and local accounts;
- the app's session on C5, C11 and C12;
- looks are shared out.

**The critical path is phase 1:**

| Step | Elapsed working days |
|---|---|
| C1 and C2 | 6–9 |
| C3 and C4 in parallel | 6–9 |
| The app's frontend | 2–3 |
| Phase 1 hardening tail (interoperability, several instances, clean install) | 4–7 |
| **Phase 1** | **18–28** |

Phases 2 and 3 then need their own interoperability and hardening: **5–8 more** elapsed days. **All three: about 23–36
elapsed working days**, if looks are turned round the same day and nothing urgent stops the sessions.

### What the pre-production rule removed (owner 2026-12-21 01:36)

| Dropped | Only there for | Saving |
|---|---|---|
| The `browser-sign-in` setting with two modes (`TOKENS` / `SESSION`), the SPA keeping its token code for a rollback window of two minor releases, and the regression run of the old flow | installations already on the old sign-in: none in production | C11 1 day, C12 1–2 days |
| Mapping old person IDs (`(issuer, sub)` → `(connection, subject)`, Entra's pairwise `sub` → `oid`) | keeping person IDs of existing installations | inside C11 / C12 |
| Converting today's name grants to IDs at the switch (look-up, IT confirmation, blocking rules) | existing grants written as names | C6 1–2 days |
| The migration rehearsal on a copy of a real installation, and the mode-switch rollback drill | the same | hardening 3–5 days, replaced by a clean-install and release-rollback proof of 1–2 |
| Owner question 12 (the rollback window) | the same | – |

**Kept, because a real dependency or a security requirement needs them:**

- the machine chain on its own routes (push-API intake and the scan bridge exist today);
- role separation and vendor support windows;
- the D-048 audit;
- permanent group IDs (D-053; the platform part is C's fix);
- D-046's one-customer key;
- a release rollback from backup.

| | Before the rule (rev 3, `ccb5729`) | Now |
|---|---|---|
| Implementation | 60–90 | **57–85** |
| Hardening | 27–43 | **25–40** |
| **Total** | 87–133 | **82–125** |
| Phase 1 (implementation + hardening) | 35–53 + 16–25 | **32–48 + 14–22** |
| Elapsed, phase 1 | 20–32 | **18–28** |
| Elapsed, all three phases | 25–40 | **23–36** |
| Embedded server for comparison (implementation; hardening) | 62–92 / 68–102 with BFF; 30–48 | 60–89 / 66–99 with BFF; 28–45 |

### Embedded authorisation server, for comparison

| | Implementation | Hardening |
|---|---|---|
| Without cookies | about 60–89 | about 28–45 |
| With the later BFF step for cookies | about 66–99 | about 28–45 |

How that comparison is reached:

- **Implementation:** C3 is replaced by the server's wiring, which is 10–15 days: hashed store, reuse detection, Vault
  signing, JWKS. C12 shrinks to the issuer change. Adding the BFF step later costs 6–10 days.
- **Hardening:** key rotation and withdrawal drills and token attacks add about 3–5 days.
- **Elapsed:** about 3–6 days more, on the critical path.

## 26. Questions (owner)

1. **The browser:** server-side sessions with an `HttpOnly` cookie instead of an embedded authorisation server
   (section 4)? *Recommendation: yes.*
2. **Customer choice on the hosted service:** by address (`<customer>.<host>`), sign-in name, or e-mail domain?
   *Recommendation: address, with sign-in name as the fallback.*
3. **LDAP library:** Spring LDAP over JNDI (no new jar) or UnboundID (TLS pooling, Apache-2.0)? *Recommendation:
   UnboundID, in the LDAP provider only.*
4. **Entra group overage** (more than 200 groups): require "groups assigned to the application" in Entra, or read
   Microsoft Graph? *Recommendation: require the Entra setting; Graph optional later.*
5. **Okta group IDs** (IDs are mandatory, section 14): a token claim that carries the group IDs, or the person's group
   IDs read from Okta's API at sign-in (an API token by secret reference, one call per sign-in)? *Recommendation: the
   claim if Okta can emit IDs in it (to be proven on a developer tenant in phase 1's first step), else the API.*
6. **Row-level security** as a second wall? *Recommendation: yes, after phase 1, in its own design note.*
7. **Dependency scanning in CI:** GitHub's dependency review or OWASP Dependency-Check? *Recommendation: GitHub's, plus
   an SBOM per release.*
8. **Group changes during a session:** wait for the next sign-in (≤ 8 h, or IT signs the person out), or keep the
   customer's refresh token (sealed) and re-read groups every 15 minutes? *Recommendation: the first; the second
   optional.*
9. **OCSP / CRL checks:** *Recommendation: off by default, a setting per connection.*
10. **Vendor support windows:** at most 72 hours, renewable; scope by default diagnostics and settings, no documents?
    *Recommendation: yes.*
11. **Hashed session IDs:** if Spring Session JDBC can't take them cleanly, accept plain IDs behind the DML-only user
    and the short idle limit? *Recommendation: decide after the first step of phase 1 proves or disproves it.*

No code, schema, version or library was added for this note.
