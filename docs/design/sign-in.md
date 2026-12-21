# Native sign-in: OIDC, SAML 2.0, LDAP / Active Directory and local accounts in the app

**Status: PROPOSAL, revision 2. The owner's approval is needed; nothing is implemented before his yes.**
Owner of the work: session A. Written 2026-12-20 / 21.

## Revision history

- **Revision 1 (2026-12-20, `b82c70b`)** recommended putting SAML, LDAP / AD and local accounts behind a login hub
  (Keycloak). Its proof of concept (`p1/A-hub-poc`, report `docs/work/PC-A-SIGNIN-report.md`) worked and found the
  tenant-isolation defect now tracked as **D-046**: when two customers' login connections share one key (provider ID,
  issuer, API audience), one customer's people reach the other's entities and staff role.
- **Owner, 2026-12-20 21:10 to 21:14:** no extra mandatory infrastructure for customers. **Authentication is native in
  the app; the hub is not used** (DECISIONS 21:14). This revision is written for that direction.
- **Owner, 22:07:** platform-core 1.4.0 is withdrawn because D-046 was released unfixed. Tenant isolation is enforced
  independently of the sign-in method; section 13 covers it.

## Contents

1. Decision and scope
2. What stays frozen, and the exact approved changes
3. The shape: one process, one issuer, one provider interface
4. The provider interface
5. Compatibility: Java 21, Spring Boot 4.2, Spring Security 7
6. Authorization Code + PKCE
7. Tokens: storage, lifetime, refresh, revocation, logout; and a backend-for-frontend session
8. Signing keys: storage, rotation, several instances
9. Local accounts: passwords, multi-factor, recovery, the emergency administrator
10. LDAP / Active Directory
11. SAML 2.0
12. OIDC to the customer's own login system (Microsoft Entra ID, Okta, others)
13. Tenant isolation at every layer, independent of the sign-in
14. Migration of today's direct OIDC sign-in, and rollback
15. Licences, vulnerability scanning, supply chain
16. Automated tests: integration, regression, negative security tests
17. Disconnected (air-gapped) installations
18. The owner's constraints
19. Threat model
20. What goes in platform-core and what in the app
21. Estimates
22. Questions

Facts marked **(verified)** were read on 2026-12-20 from the libraries' own published POMs, jars or docs, or from the
code (platform-core `next`, the first app's `next`). **(not verified)** marks what still needs checking.

## 1. Decision and scope

The approved direction (DECISIONS 21:14), taken as fixed by this note:

1. An **embedded Spring Security Authorization Server** inside the app: same process, same database. No extra server,
   container or database for the customer.
2. **One authentication provider interface** for OIDC, SAML, LDAP / AD and local accounts.
3. **Spring Security SAML with OpenSAML 5**, fetched from a restricted, trusted Maven repository configuration that
   admits only `org.opensaml` and `net.shibboleth` from that repository.
4. **Local accounts in the app's existing database.**
5. **One app-issued token for every provider.** The app's API trusts only its own issuer.
6. **Per-customer sign-in configuration in the IT Admin screen.**
7. External identity hubs only as an optional future integration. They would simply be one more OIDC or SAML provider.

The note covers the sign-in only. What a signed-in person may do (roles, permissions, document rules, workflows) stays
in the app (section 18).

## 2. What stays frozen, and the exact approved changes

**Frozen today** (the app's own rules): "Enterprise Identity R1 and OIDC session continuity". The browser flow is
Authorization Code + PKCE, with refresh tokens in `sessionStorage`, refresh before expiry, rotation and concurrent
refreshes handled, a refused refresh failing closed, and sign-out clearing everything. The rest:

- the API as a stateless JWT resource server, deny by default: the first app's `SecurityConfig` builds
  `NimbusJwtDecoder.withIssuerLocation(issuer)` with a key cache and platform-core's `RequiredAudienceValidator`,
  `SessionCreationPolicy.STATELESS`, `oauth2ResourceServer().jwt()`, `anyRequest().authenticated()` (verified, the app's
  `next`). The switch of section 14 changes only which issuer that decoder trusts (and, in process, where its keys come
  from), not the chain;
- the IT tenant owning sign-in configuration (`TENANT_AUTH_MANAGE`), with activation only after a fresh passing test
  of the exact version;
- the role and tenant boundary.

**Approved changes** (owner 21:11), and only these:

| Area | Approved change | What this note asks of it |
|---|---|---|
| IT Admin screen | Changes approved | One connection form per provider type (OIDC, SAML, LDAP / AD, local), draft → test → activate → roll back as today; the local-account list; MFA policy per customer |
| Test sign-in | Approved in general | A test per provider type before activation: OIDC as today, plus SAML metadata, LDAP bind and search, local-account policy check (D's `SamlTestSignIn` / `LdapTestSignIn`, PR #133) |
| Tenant identity enforcement | Approved | One login connection belongs to exactly one customer, enforced in the database and in every lookup (section 13, D-046) |

**Not approved yet, and part of this proposal** (each needs the owner's yes with the note):

- the issuer the SPA and the API trust changes from the customer's system to the app's own (section 14);
- if recommended in section 7, the browser holding a session cookie instead of tokens.

The frozen behaviour that survives unchanged: PKCE, refresh before expiry, fail-closed refresh, full sign-out, the
stateless API, deny by default, entity choice re-checked on every request, the role boundary.

## 3. The shape: one process, one issuer, one provider interface

```
 browser ──(1) /oauth2/authorize + PKCE──────────────►  the app (one process)
                                                        ├─ Authorization Server (issuer = the app's own URL)
                                                        │    login page → which customer? → that customer's provider
 customer's IdP ◄──(2) OIDC / SAML redirect, or ──────  ├─ Provider: OIDC client  | SAML SP | LDAP bind | local account
 LDAP server    ◄──     LDAP bind (server side) ──────  │    → AuthenticatedIdentity (platform-core, unchanged type)
                                                        ├─ Customer + entity admission (platform-core admission)
 browser ◄──(3) code → app-issued tokens ─────────────  ├─ Token service: signs with the app's key (section 8)
 browser ──(4) API calls with the app's token ───────►  └─ API: resource server trusting only the app's issuer
```

- **Which customer** (step 1). The login page asks for the e-mail address or the customer's sign-in name, or the
  customer comes from the address (`https://<customer>.<host>`) on the hosted service. On premises there is one
  customer per installation, so the step is skipped. The answer only chooses the provider. **Admission never trusts
  it:** the customer is the one the provider connection belongs to (section 13).
- **The token** is the app's own. It carries a stable person ID, the customer (tenant ID), the provider type and
  connection, and the groups as the provider gave them. Entity and role admission run on it as today.
- **Machines** (push APIs) keep their own path (`PushCaller`). Client credentials may later come from the same
  Authorization Server (question 7).

## 4. The provider interface

One small interface in platform-core (package `com.documentplatform.identity.login`, section 20). Each provider type
implements it, and the Authorization Server's login step calls it.

```java
public interface SignInProvider {
    ProviderType type();                                   // OIDC, SAML, LDAP_AD, LOCAL
    /** Starts a browser sign-in (redirect to the IdP) or shows a form (LDAP, local). */
    SignInStep start(LoginConnection connection, SignInRequest request);
    /** Finishes it: the IdP's answer, or the form's user name and password. */
    SignInOutcome finish(LoginConnection connection, SignInAnswer answer);
}
// SignInOutcome = Signed(AuthenticatedIdentity, SignInFacts{amr, mfaDone, authTime}) | Refused(PlatformCode)
```

- The connection is today's `idn_login_connection` row, extended per type (section 14). `provider_type` already
  allows `OIDC`, `SAML` and `LDAP_AD`; `LOCAL` is added.
- `AuthenticatedIdentity` is today's type. Admission (`EntityMembershipResolver`, `PlatformGroupAuthorization`, and
  D-046's one-customer rule) runs on it, the same for every provider.
- **Stable person ID:** `(connection ID, provider subject)`: OIDC `sub`, SAML `NameID` (persistent) or a configured
  attribute, LDAP `objectGUID` / `entryUUID`, local account ID. Never the e-mail address, which changes and can be
  reused.
- Every refusal is a `PlatformCode` (`IDN_LOGIN_*`). The text never names the person, the group or the password.

## 5. Compatibility: Java 21, Spring Boot 4.2, Spring Security 7

| Piece | What Spring Boot 4.2.1 manages | Notes |
|---|---|---|
| Spring Framework | 7.1.1 (verified, BOM) | as today |
| Spring Security | 7.2.1 (verified, BOM) | as today |
| **Authorization Server** | `org.springframework.security:spring-security-oauth2-authorization-server` **7.2.1**, part of Spring Security 7 itself, in its BOM (verified: `spring-security-bom` 7.2.1 lists it, and its POM depends on `spring-security-web`, `-oauth2-core`, `-oauth2-jose`, `-oauth2-resource-server` 7.2.1). Boot starters `spring-boot-starter-security-oauth2-authorization-server` and `spring-boot-starter-oauth2-authorization-server` (both in the BOM; which one is the preferred name is not verified) | No separate release line any more, so no version skew between the server and Spring Security. Its JSON mapping uses Jackson 3 (`tools.jackson.core:jackson-databind`, compile scope; verified). A Jackson 2 mapper is in the jar, optional, so platform-core's "no Jackson 2" rule holds |
| SAML service provider | `spring-security-saml2-service-provider` 7.2.1 (verified) | depends on **OpenSAML 5.2.3** at compile scope (`opensaml-saml-api`, `-saml-impl`; verified). OpenSAML is not on Maven Central (section 15) |
| LDAP | `spring-security-ldap` 7.2.1, `spring-ldap-core` 4.2.1, UnboundID LDAP SDK 7.0.7 (verified, BOM) | JNDI under Spring LDAP, or UnboundID directly |
| Sessions shared across instances | Spring Session 4.2.0 (verified, BOM: `spring-session-bom`) | the JDBC store, in the app's database |
| Java | 21 | the jars are built with JDK 25 (`Build-Jdk-Spec: 25`) for a Java 17 baseline (Spring Security 7's; not verified per class file) |

**No framework upgrade is needed.** Everything is in the Boot 4.2 line the platform already uses. The only new
repository is OpenSAML's.

## 6. Authorization Code + PKCE

- The SPA keeps its flow: `/oauth2/authorize` with `code_challenge` (S256), `state`, then `/oauth2/token` with the
  verifier. Only the issuer changes, to the app's own. The SPA's code (`auth.ts`) already reads the issuer and client
  ID from the installation's `config.json`.
- The SPA is a **public client** (no secret) with PKCE required, exact redirect URIs (no wildcards), and only the
  `authorization_code` and `refresh_token` grants. The authorization endpoint refuses `plain` PKCE and a missing
  `code_challenge`.
- The authorization code is single use, lives 60 s, and is stored hashed (section 7).
- Upstream, the app is itself a client of the customer's OIDC system and uses PKCE and `nonce` there too (section 12).

## 7. Tokens: storage, lifetime, refresh, revocation, logout; and a backend-for-frontend session

### 7.1 With tokens in the browser (today's frozen flow, pointed at the app)

| | Proposal |
|---|---|
| Access token | JWT, signed by the app (section 8), **5 minutes**. Claims: `iss` (the app), `aud` (the app's API), `sub` (stable person ID), `tid` (customer), `cid` (login connection), `amr`, `auth_time`, `groups`. No e-mail or name unless the app asks |
| Refresh token | Opaque, **rotated on every use**, idle limit 30 minutes, absolute limit 8 hours (customer settings within platform limits). **Reuse detection:** a used refresh token presented again revokes the whole chain. The server does not do this by itself (`reuseRefreshTokens(false)` gives rotation only; not verified that it detects reuse), so platform-core adds it |
| Storage on the server | The server's JDBC store keeps token and code **values** in plain columns (verified: `oauth2-authorization-schema.sql` has `access_token_value`, `refresh_token_value`, `authorization_code_value` as `blob`). Platform-core supplies its own `OAuth2AuthorizationService` that keeps only a **SHA-256 hash** of codes and refresh tokens, and no access-token value. A database copy then gives no usable token. Tables per the jar's SQL with PostgreSQL types (`text`, `timestamptz`, as the SQL's own header says), in the identity schema step |
| Revocation | `/oauth2/revoke` (built in). "Sign this person out everywhere" / "disable account" sets a per-person `not_before`, which the API checks from a short cache. An access token then dies within the cache time (≤ 30 s), not only at its 5-minute expiry |
| Logout | The SPA revokes the refresh token, then calls the server's OIDC end-session endpoint. The server ends its session and, when the provider supports it, sends the person on to the upstream logout (OIDC RP-initiated logout, SAML single logout). The SPA clears `sessionStorage` as today |

### 7.2 A backend-for-frontend (BFF) session instead

**What it is:** the browser never holds a token. After sign-in, the app sets one session cookie (`__Host-` name,
`HttpOnly`, `Secure`, `SameSite=Strict`, path `/`). Tokens stay on the server, tied to that session. The API accepts
the cookie for browser calls, with a CSRF token on every state-changing call. It keeps accepting bearer tokens for
machines.

| | Tokens in the browser (7.1) | BFF session |
|---|---|---|
| A cross-site scripting bug | can read and send away the access and refresh tokens (`sessionStorage` is readable by script) | can act while the page is open, but cannot carry a token away |
| The frozen browser flow | unchanged, apart from the issuer | **changes**: `auth.ts` loses token handling, refresh and storage; calls carry the cookie and a CSRF header |
| Server state | the server keeps authorizations anyway | one session per signed-in person (Spring Session JDBC in the app's database, verified managed by Boot) |
| Several instances | stateless API | sessions shared through the database; no sticky routing needed |
| CSRF | not needed (bearer header) | needed: Spring Security's CSRF token, plus `SameSite=Strict` |
| Standards | allowed for public clients with PKCE | the IETF "OAuth 2.0 for Browser-Based Applications" draft names the BFF the most secure pattern (not verified against its latest revision) |
| Size | none beyond section 6 | ~6–10 days (section 21), most of it in the app's frontend |

**Recommendation: the BFF session, as the target of this same project**, for these reasons:

- The Authorization Server needs a server-side login session anyway.
- The app and the server are one origin, so the cookie needs no cross-site rules.
- It removes token theft by script, the main browser risk for a document product.

It changes the frozen browser flow, so it needs the owner's explicit yes. **Order:** first the embedded server with
today's PKCE flow (7.1), so that migration (section 14) changes only the issuer. Then the BFF behind a setting, with
the PKCE flow kept as the rollback for one release.

## 8. Signing keys: storage, rotation, several instances

- **Algorithm:** ES256 (P-256) for app-issued JWTs. RS256 is offered for a resource that cannot read ES256.
- **Where the private key lives. Recommendation: in Vault Transit.**
  - The app asks Transit to sign each token (`transit/sign/<key>` on an `ecdsa-p256` key), and the private key never
    enters the app. A JWT's ES256 signature is the raw `R || S` pair, while Transit returns ASN.1 DER by default, so
    the call asks for `marshaling_algorithm=jws` (Vault's Transit API; to be proven on Vault in the first step, as the
    licence signer was).
  - Platform-core already signs licences this way (`VaultTransitSigner`).
  - Tokens are signed only at sign-in and refresh, not on every API call, so one Vault call per issue is affordable.
  - When Vault is down, no new tokens can be issued, while existing ones keep working. That is the same dependency
    the app's encryption already has.
  - *Alternative (question 3):* a key pair generated by the app, its private key sealed with platform-crypto's
    `ValueCipher` under an installation key in the existing database, opened in memory at start.
- **JWKS:** `/oauth2/jwks` publishes the current key and the next one (published ahead of use), and keeps the
  previous key until the longest token signed with it has expired (refresh tokens are opaque, so ≤ 5 min plus clock
  skew). Rotation is a command and a schedule (default 90 days). A key that may be compromised is withdrawn at once:
  its tokens die, and people sign in again.
- **Several instances:** keys, authorizations, sessions, the SAML request store and replay cache, and lock-out
  counters all live in the shared database or Vault. No instance holds state another needs. Clock skew allowed: 60 s.
- **The app's own API** checks tokens with the same JWKS, in process (no HTTP call to itself).

## 9. Local accounts: passwords, multi-factor, recovery, the emergency administrator

- **Where:** the app's existing database (identity schema, a new table `idn_local_account`). Per customer, never
  shared across customers. The person ID is the account ID.
- **Password storage:**
  - **Argon2id**, m = 19 MiB, t = 2, p = 1 (OWASP Password Storage Cheat Sheet's first set; verified 2026-12-20).
  - Through Spring Security's `Argon2PasswordEncoder`, which needs Bouncy Castle (`bcprov-jdk18on` 1.87, MIT;
    platform-integration-sftp already uses it).
  - A FIPS installation uses PBKDF2-HMAC-SHA256 with 600,000 iterations instead (OWASP).
  - Hashes carry their parameters, so they are re-hashed on the next sign-in when the parameters change.
- **Password policy (NIST SP 800-63B-4, final July 2025; verified):**
  - **Length:** at least 15 characters when the password is the only factor, at least 8 with a second factor. At
    least 64 allowed. All printable characters and spaces allowed.
  - No composition rules and no forced periodic change. A change is forced only on evidence of compromise.
  - New passwords are checked against a blocklist of common and breached passwords, shipped as a file so it works
    offline (section 17).
  - **Throttling:** at most 100 consecutive failures, then a lock-out, with growing delays before that. Counted per
    account and per source address.
- **Multi-factor:**
  - **TOTP** (RFC 6238; about 50 lines on `javax.crypto.Mac`, no library). The secret is sealed with `ValueCipher`.
    Each code is accepted only once (the last step is stored), and attempts are rate-limited (NIST).
  - **Passkeys / WebAuthn:** Spring Security 7 supports them. The library it uses and its licence are not verified.
  - MFA policy per customer: required for everyone, for administrators, or optional. Always required for the
    emergency administrator and platform staff. External providers say whether they did MFA (`amr`, `acr` from OIDC;
    `AuthnContextClassRef` from SAML). A customer may require it, and a sign-in without it is refused.
- **Account recovery:**
  - A one-time link by e-mail (platform-notifications), valid 30 minutes, used once, stored as a hash.
  - Then a new password **and**, when MFA is set, the second factor or a recovery code. Ten single-use recovery codes,
    stored hashed, are shown once when MFA is set up.
  - An administrator reset sends the person a link and never sets a password. A temporary password is used only when
    the person has no e-mail, shown once, and must be changed at the next sign-in (the agreed login design).
  - Recovery never says whether an account exists.
- **Emergency administrator (on premises, as approved earlier):**
  - One local account per installation, **off by default**.
  - Switched on by a server command on the machine (`<app> emergency-admin enable --for 2h`), which prints a one-time
    set-up link valid for 15 minutes.
  - Requires MFA set up on first use, and is switched off again automatically when the time ends.
  - Each enable, sign-in and action is in the audit log, and an alert goes to the configured channel.
  - It holds platform roles only, never an entity's documents, unless the app grants them for that session.

## 10. LDAP / Active Directory

- **Connection:** `ldaps://` or `ldap://` with StartTLS; plain only on this machine under a development licence, as
  for issuers today. The host name in the certificate is always checked (JNDI checks it for LDAPS by default since
  JDK 8u181 / 11.0.1; verified from JDK notes via search results; never switched off). Trust comes from the system
  store plus the installation's private CA (`platform.outbound.private-ca-file`). Connect and read timeouts are set,
  referrals are not followed, and connections are pooled for TLS too (JNDI pools only plain connections unless told,
  so platform-core uses its own pool or UnboundID's; question 4).
- **Sign-in:** search-then-bind.
  - **Search:** a service account (bind DN, password by secret reference through `SecretResolver`, never logged)
    finds exactly one entry by the configured filter. None, or more than one, refuses.
  - **Bind:** then a bind as that entry's DN with the person's password.
  - **Empty passwords are refused before any call:** an LDAP bind with a DN and an empty password is an
    unauthenticated bind that many servers accept.
- **Injection:** the user name is escaped for filters (RFC 4515: `*`, `(`, `)`, `\`, NUL) and for DNs (RFC 4514),
  using Spring LDAP's `LdapEncoder` or UnboundID's `Filter.encodeValue` / `RDN.escape`. Filters come only from the
  connection's template with one placeholder. User input is never concatenated.
- **Groups:** AD `memberOf`, or a group search; nested groups only when configured (the AD in-chain rule
  `1.2.840.113556.1.4.1941`). Group values exactly as read, as today.
- **Person ID:** `objectGUID` (AD) or `entryUUID`, never the DN, which changes on a move.
- **Credentials in memory:** the person's password lives only for the bind, in a `char[]` cleared afterwards. It is
  never in a log, exception, `toString` or session.
- **Test sign-in:** D's `LdapTestSignIn` (PR #133), before a connection is activated.

## 11. SAML 2.0

- **Library:** `spring-security-saml2-service-provider` 7.2.1 with OpenSAML 5.2.3 (`OpenSaml5AuthenticationProvider`,
  verified). SP-initiated only. **IdP-initiated sign-in is off**: it cannot be tied to a request and is the classic
  replay and injection route.
- **What is checked, by the library unless marked:**
  - **Signatures:** the response or the assertion signed (we require the **assertion** signed, or the response signed
    with the assertion inside it), by the IdP's current certificate from its metadata.
  - **Algorithm allow-list:** RSA-SHA256 or better, ECDSA-SHA256 or better. SHA-1 refused (platform-core adds the
    allow-list; the default list is not verified).
  - **Statements:** issuer, audience (our SP entity ID), recipient and destination (our ACS address),
    `SubjectConfirmationData` `NotOnOrAfter`, `Conditions` `NotBefore` / `NotOnOrAfter`, all within 60 s of clock
    skew.
  - **`InResponseTo`** against the stored request. Spring keeps the request in the HTTP session by default, or in a
    cache (`CacheSaml2AuthenticationRequestRepository`; verified in the jar). Platform-core stores it in the database,
    so that several instances work.
  - **Replay:** Spring Security has **no assertion-ID replay cache** (verified: the 7.2.1 jar has no replay class), so
    platform-core adds one. Each assertion ID is stored in the database until its `NotOnOrAfter`, a unique index
    refuses the second use, and it is shared by every instance.
  - **XML:** OpenSAML's hardened parser pool (no DTDs, no external entities); a response size limit before parsing.
  - **Encrypted assertions** supported (our decryption key, section 8 storage). A customer may require them.
- **Certificate rotation:**
  - The IdP's metadata is read from its address on a schedule, with its signature checked against a pinned
    certificate when the IdP signs it, or uploaded by IT.
  - Two signing certificates may be present during a rotation. Either is accepted, and the old one is removed when the
    metadata drops it.
  - Our SP keys are rotated the same way: new SP metadata with both keys published, then the switch.
  - Expiry warnings at 30 / 7 / 1 days through platform-monitoring.
- **Attributes:** the stable person ID from a persistent `NameID` or a configured attribute; groups from a configured
  attribute.
- **Test sign-in:** D's `SamlTestSignIn` (PR #133).

## 12. OIDC to the customer's own login system (Microsoft Entra ID, Okta, others)

- The app is a confidential OIDC client of the customer's system (`spring-security-oauth2-client`). There is one
  registration per login connection, read from the database (a `ClientRegistrationRepository` over
  `idn_login_connection`, not static properties).
- **Client authentication:** `private_key_jwt` (the key in Vault, section 8) recommended, or a client secret by secret
  reference. PKCE and `nonce` always. Issuer and audience validated, and the ID token's signature checked from the
  customer's JWKS (fetched through `platform.outbound.*`, as the test sign-in does today).
- **Groups:** from the ID token or userinfo claim configured per connection (Entra: group object IDs or names, with
  the overage case, more than 200 groups, needing a Graph call: question 5).
- **Discovery** through the existing `OidcTestSignIn` checks before activation.

## 13. Tenant isolation at every layer, independent of the sign-in

D-046 showed that isolation must not rest on one lookup. The rule: **every layer that holds or serves a customer's
data checks the customer itself, from the verified token, and a gap in one layer is caught by the next.**

| Layer | Rule | Today / to do |
|---|---|---|
| Sign-in | **One login connection, one customer.** A connection's key (provider type, issuer / entity ID / LDAP URL, audience) is unique per product **in the database** across customers: a partial unique index over the ACTIVE rows on a stored **normalised** form of the issuer (scheme and host lower case, default port dropped, trailing slash ignored, path case kept: E's D-046 test 12), so `https://x` and `https://X:443/` are one key. Every lookup refuses a key two customers match | Today `idn_login_connection_one_active` is per customer and product only (`V1__identity.sql`). C's minimum fix #141 refuses shared keys in the lookups and at activation; a schema index is the lasting form (identity V7). E's race test shows the lookup must check in the same statement (A's look on #141) |
| Token | The customer (`tid`) is set by the server from the connection, never from the login page's choice or a request parameter | new |
| API | Every request: token's `tid` = the entity's customer; the chosen entity re-checked (today's `X-Selected-Tenant-Id` rule); deny by default | partly today (entity check); `tid` check new |
| Database | Every row carries its entity (and so its customer). Recommended as a second wall: PostgreSQL row-level security on the app's tables with the customer and entity set per transaction (question 6) | entity columns today; row-level security not today |
| Document storage | Stored files sealed under the entity's own key (1.4.0's entity keys, `CRYPTO_WRONG_ENTITY` refuses a wrong entity before any key is used); storage paths per entity | built in platform-crypto; the app's storage to use it |
| Search indexes | Every query filtered by entity in the query itself, never after; index fingerprints per customer (`Fingerprinter`) | app |
| Caches | Every cache key starts with customer and entity; no shared "last result" caches | app and platform (review) |
| Background jobs | Each job item carries its entity; the job sets the context before touching data and clears it after (`platform-jobs`) | partly |
| Logs and audit | Customer and entity on every audit line; never another customer's data in one | today |

**Negative tests for every row** (section 16), written as attacks: two customers with the same group names, issuers,
user names and e-mail addresses on one installation, each trying to reach the other through every API, job and
search.

## 14. Migration of today's direct OIDC sign-in, and rollback

**Today:** the SPA signs in directly at the customer's OIDC system (the first customer's Okta, others on Microsoft
Entra ID), and the API trusts that issuer.

**Steps per installation:**

1. **Install the release.** The embedded server is present but switched off (`platform.identity.login.enabled=false`).
   Nothing changes.
2. **Set up:**
   - The schema step creates the new tables.
   - IT registers the app at the customer's system as a confidential client with the new redirect URI
     (`https://<app>/login/oauth2/code/<connection>`). This is a **customer IT action**, done once.
   - IT enters the client ID and secret reference on the IT Admin screen.
   - The test sign-in passes.
3. **Switch:** one setting switches the SPA's `config.json` issuer and the API's trusted issuer to the app's own.
   - People sign in once more and keep their identity: the stable person ID maps the old `(issuer, sub)` to the new
     connection's `(connection, sub)` through a mapping step that runs at the switch.
   - Grants are unchanged (group names are the same, from the same system).
4. **Transition window:** for one release, the API may accept both its own tokens and the old issuer's
   (`accept-previous-issuer`, time-limited, off by default), so that open sessions don't break at the switch. The
   one-issuer rule returns when the window ends.

**Rollback:** the same setting back. The SPA and API trust the customer's issuer again, and nothing has been deleted:
the old connection row and the customer's original app registration are untouched. Rollback stays possible until the
old path is removed, two minor releases after the switch at the earliest, on the owner's word. Local accounts created
after the switch have no equivalent in the old path, so rollback is refused while any exist, unless IT accepts losing
them.

**Machine clients:** unchanged by the switch (their own issuer, `PushCaller`).

## 15. Licences, vulnerability scanning, supply chain

| Library | Licence | Where from |
|---|---|---|
| Spring Security 7.2.1 (incl. Authorization Server, SAML, LDAP), Spring Session 4.2.0, Spring LDAP 4.2.1 | Apache-2.0 | Maven Central |
| OpenSAML 5.2.3 (`org.opensaml`), Shibboleth support libraries (`net.shibboleth`) | Apache-2.0 per the project; its POMs declare no `<licenses>` (verified), so the jars' own licence files are to be read before use (not verified) | **Shibboleth repository only** (`https://build.shibboleth.net/maven/releases/`): Shibboleth does not publish to Central (verified, its "Use of Maven Central" page) |
| OpenSAML's own dependencies: Apache Santuario `xmlsec`, Guava, and others listed in `opensaml-saml-impl` 5.2.3's POM (verified list; scope per artifact not verified) | Apache-2.0 (not verified per artifact) | Central |
| Bouncy Castle 1.87 | MIT | Central |
| UnboundID LDAP SDK 7.0.7 (if used) | Apache-2.0 (one of four offered) | Central |

**The restricted repository:**

- Maven 3.9's remote repository filtering: `aether.remoteRepositoryFilter.groupId=true` with a group list for the
  Shibboleth repository holding only `org.opensaml` and `net.shibboleth`. Every other artifact can never come from it.
  (Maven 3.9 feature; the exact property names to be proven in CI, not verified.)
- `checksumPolicy=fail` on it.
- The SAML part is a **separate module** (`platform-identity-login-saml`, section 20). An app without SAML never needs
  the repository at all.

**Scanning:** the existing dependency updates (Dependabot) and GitHub's dependency alerts, plus a dependency check in
CI (OWASP Dependency-Check or GitHub's dependency review, question 8), and an SBOM (CycloneDX) attached to every
release. A High or Critical finding in a sign-in dependency blocks the release. OpenSAML's security advisories are
watched by hand: they come from Shibboleth, not GitHub.

## 16. Automated tests: integration, regression, negative security tests

- **Integration, every CI run, no internet:**
  - **OIDC:** platform-core's `MockIssuer` as the customer's system.
  - **LDAP:** UnboundID's in-memory server (LDAPS and StartTLS with test certificates, AD-like `memberOf`).
  - **SAML:** a test IdP built from OpenSAML in the testkit, signing test responses.
  - **Local accounts.**
  - The full PKCE flow against the embedded server, driven over HTTP as the hub proof did.
- **Interoperability, before a release (not every CI run):** real Microsoft Entra ID and Okta developer tenants, ADFS
  or a Keycloak SAML realm, Active Directory (Samba AD in a test container), OpenLDAP.
- **Regression:** today's frozen-flow tests (`e2e-oidc`) pass unchanged in the PKCE mode. Every refusal code has a
  test.
- **Negative security tests, each a written attack that must fail:**
  - **PKCE and redirect:** a code without its verifier; `plain` PKCE; a redirect URI one character off; a code used
    twice.
  - **Refresh tokens:** a refresh token used twice (the chain revoked); a token after `not_before`; a token signed with
    a withdrawn key.
  - **Tokens:** `alg=none`; a token from another issuer; a token for another audience.
  - **SAML:**
    - an unsigned assertion;
    - a signature wrapping attack (a signed assertion moved inside an unsigned one);
    - a replayed assertion on a second instance;
    - an IdP-initiated response;
    - an expired `NotOnOrAfter`;
    - an assertion for another SP;
    - XXE in the XML;
    - SHA-1.
  - **LDAP:** filter injection (`*)(uid=*`); an empty password; a DN with special characters; a certificate for
    another host.
  - **Local accounts:** lock-out after 100 failures; a TOTP code reused; recovery-link reuse; account enumeration by
    timing or message.
  - **Tenant isolation:** the section 13 attacks, including E's D-046 reproduction kept as a regression suite.
- **Web scan:** the first app's web scan covers the login pages.

## 17. Disconnected (air-gapped) installations

- Everything runs inside the app and the existing database and Vault. Nothing calls the internet.
- The breached-password list is shipped as a file and updated with each release. An online check
  (k-anonymity range query) is off by default and never needed.
- **SAML metadata** can be uploaded as a file. **OIDC discovery and JWKS** are fetched from the customer's system on
  the local network through `platform.outbound.*` (internal addresses allowed on premises).
- **Certificates:** checked against the installation's private CA. Online revocation checks (OCSP / CRL) are a
  setting, off when unreachable (question 9).
- **The build:** OpenSAML comes through the customer's or our internal Maven mirror carrying the Shibboleth group
  filter. A release bundle can be built offline with `scripts/build-release.*`.

## 18. The owner's constraints

- **Product independence:** platform-core gets only generic modules: provider types, the server's wiring, local
  accounts, tests. No product name, screen, role or workflow. The login page's look and texts are the app's.
- **Permissions stay in the app:** roles, document rules and workflows are the app's (`EntityRoleCatalog` as today).
  The sign-in only says who the person is and which customer and groups.
- **No mandatory extra server, container or database:** the server runs in the app process, its tables are in the
  app's database, and keys are in the Vault the app already needs.
- **No major framework upgrade:** none needed (section 5). Spring Boot 4.2 and Spring Security 7.2 as today.
- **Migration and rollback:** section 14.

## 19. Threat model

Assets: documents and case data per entity; people's credentials; app-issued tokens and signing keys; customer
configuration (connections, secrets by reference); the audit log.

| STRIDE | Threat | Where | Control (section) |
|---|---|---|---|
| Spoofing | Forged token | API | ES256 signature from the app's key only, `iss` / `aud` / `exp` checked, `alg` allow-list (8, 16) |
| Spoofing | Forged or replayed SAML assertion | SAML | assertion signature, algorithm allow-list, `InResponseTo`, replay cache across instances, IdP-initiated off (11) |
| Spoofing | Password guessing, credential stuffing | local, LDAP | throttling and lock-out, blocklist, MFA (9, 10) |
| Spoofing | LDAP unauthenticated bind with an empty password | LDAP | refused before the call (10) |
| Spoofing | Person of customer A signs in through a connection shared with B | sign-in | one connection, one customer, in the schema and every lookup (13, D-046) |
| Tampering | LDAP filter or DN injection | LDAP | RFC 4515 / 4514 escaping, fixed templates (10) |
| Tampering | Changed redirect URI, stolen code | authorize | exact redirect URIs, PKCE S256, single-use 60 s codes (6) |
| Tampering | XML external entity / signature wrapping | SAML | OpenSAML's hardened parser, size limit, wrapping tests (11, 16) |
| Repudiation | Denied administrator action | IT Admin, emergency admin | audit entry per change and sign-in, insert-only history (2, 9) |
| Information disclosure | Token theft by script | browser | BFF session (7.2); until then 5-minute access tokens, rotated refresh tokens with reuse detection |
| Information disclosure | Database copy yields tokens | server store | codes and refresh tokens stored as hashes, no access-token values (7.1) |
| Information disclosure | Signing key leak | keys | key in Vault Transit, never in the app; rotation; withdrawal (8) |
| Information disclosure | One customer's data in another's search, cache or job | data layers | the section 13 table; negative tests |
| Information disclosure | Account enumeration | login, recovery | same answer and timing for unknown accounts (9) |
| Denial of service | Lock-out of a real person by an attacker | local | per account and per address counting, delays before lock-out, administrator unlock (9) |
| Denial of service | Vault down | tokens | existing tokens work; sign-in refused with a clear code; health shows it (8) |
| Denial of service | Another customer's admin activates a colliding connection | IT Admin | refused at activation (`IDN_CONNECTION_KEY_IN_USE`, #141); unique index (13) |
| Elevation of privilege | Customer group named like the staff group gets platform roles | admission | platform roles only from the installation's staff connection, never a customer's (13, D-046 finding 2) |
| Elevation of privilege | Emergency administrator left on | on premises | off by default, time-limited, MFA, alert (9) |

## 20. What goes in platform-core and what in the app

**platform-core (new modules, product-neutral, package `com.documentplatform.identity.login`):**

| Module | What |
|---|---|
| `platform-identity-login` | `SignInProvider` and the outcome types; local accounts (store interface, Argon2id / PBKDF2, policy, blocklist, TOTP, recovery codes and links); the LDAP provider (JNDI or UnboundID; question 4); the stable person ID; `IDN_LOGIN_*` codes |
| `platform-identity-login-saml` | the SAML provider over Spring Security SAML / OpenSAML 5; replay cache and request store interfaces; the algorithm allow-list. Separate so that only SAML apps need the Shibboleth repository |
| `platform-identity-login-spring` | the embedded Authorization Server's wiring: filter chains, the hashed `OAuth2AuthorizationService`, the token customiser (claims of section 7), the Vault Transit signing key source and JWKS, `not_before` revocation, Spring Session JDBC, the OIDC client registrations from the database, the BFF session (later), `platform.identity.login.*` settings |
| `platform-identity-jdbc` (new schema version) | `idn_local_account`, `idn_login_connection` extended per provider type with the cross-customer unique key, the server's tables (PostgreSQL types), SAML request and replay tables, sessions |
| `platform-identity-testkit` | in-memory stores; the test SAML IdP; UnboundID test directory; `MockIssuer` as today |

**The app:**

- the login page (look, texts, the customer choice);
- the IT Admin screens per provider type and for local accounts;
- the switch and transition window settings;
- the emergency administrator command;
- its roles and permissions;
- the BFF changes in its frontend;
- its own isolation checks (search, caches, storage, jobs) with the section 13 tests.

## 21. Estimates

Person-days of focused engineering, ranges. **Assumptions:**

- the sessions as today, with A for platform-core sign-in, the app's own session for its screens, and C, D and E for
  looks;
- no external security vendor;
- the owner's approval of this note with at most small changes;
- Microsoft Entra ID and Okta developer tenants available for interoperability;
- excludes the owner's review time and D-046's 1.4.1 (in progress).

**A. Implementation**

| Part | Days |
|---|---|
| Provider interface, outcome types, stable person ID, codes | 3–4 |
| Local accounts: store, Argon2id, policy, blocklist, TOTP, recovery, emergency administrator (platform part) | 8–12 |
| LDAP / AD provider (on D's test sign-in) | 4–6 |
| OIDC upstream provider, registrations from the database | 4–6 |
| SAML provider, replay cache, request store, metadata refresh, separate module and repository filter | 8–12 |
| Embedded Authorization Server wiring: PKCE, tokens, hashed store, reuse detection, `not_before`, logout, Vault signing and JWKS rotation, sessions across instances | 10–15 |
| Identity schema version, setup step, the one-customer unique key | 3–5 |
| BFF session (platform part and the app's frontend) | 6–10 |
| The app: login page, IT Admin screens per type, local-account admin, switch and transition window, emergency command | 12–18 |
| Guides and design updates | 3–5 |
| **Total** | **61–93** |

**B. Security hardening and production readiness**

| Part | Days |
|---|---|
| Negative security test suite (section 16), the tenant-isolation attacks across the app's layers | 8–12 |
| Interoperability: Entra ID, Okta, ADFS / another SAML IdP, Active Directory, OpenLDAP | 5–8 |
| Several instances, failover, Vault down, clock skew; load at sign-in peaks | 3–5 |
| Key rotation and withdrawal drills; SAML certificate rotation drill | 2–3 |
| Migration rehearsal on a copy of a real installation, and a rollback drill | 3–5 |
| Air-gapped install proof | 2–3 |
| Threat model review with an independent session, fixes | 3–5 |
| Supply chain: repository filter proof, SBOM, dependency check in CI, licence review of OpenSAML's set | 2–3 |
| Row-level security as a second wall (if question 6 is yes) | 5–8 |
| **Total** | **33–52** (28–44 without row-level security) |

## 22. Questions (owner)

1. **The browser:** the BFF session (section 7.2) as the target, after a first release with today's PKCE flow pointed
   at the app? *Recommendation: yes.*
2. **Customer choice on the hosted service:** by e-mail domain, by sign-in name, or by address (`<customer>.<host>`)?
   *Recommendation: address, with sign-in name as the fallback; e-mail domains are not unique enough to decide
   alone.*
3. **Signing key:** Vault Transit (key never in the app) or a key sealed in the database? *Recommendation: Vault
   Transit.*
4. **LDAP library:** Spring LDAP over JNDI (no new jar) or UnboundID (better TLS pooling, Apache-2.0)?
   *Recommendation: UnboundID in the LDAP provider only.*
5. **Entra ID group overage** (more than 200 groups: the token carries a link, not the groups): read groups from
   Microsoft Graph (an extra call and permission), or require group filtering in Entra? *Recommendation: require the
   filtering in Entra ("groups assigned to the application"), no Graph call.*
6. **Row-level security** in PostgreSQL as a second wall for tenant isolation? *Recommendation: yes, after the sign-in
   itself; its own design note.*
7. **Machine clients** through the same Authorization Server (client credentials), or keep today's `PushCaller`
   path? *Recommendation: keep `PushCaller` for now; revisit after the sign-in ships.*
8. **Dependency scanning in CI:** OWASP Dependency-Check or GitHub's dependency review? *Recommendation: GitHub's
   (no extra database to keep), plus an SBOM per release.*
9. **Online certificate revocation checks** (OCSP / CRL) for SAML and LDAP certificates: on where reachable, or off?
   *Recommendation: off by default, a setting per connection.*
10. **Rollback window:** two minor releases after a customer's switch? *Recommendation: yes.*

No code, schema, version or library was added for this note.
