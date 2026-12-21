# Sign-in methods beyond OIDC: LDAP / Active Directory, SAML 2.0, local accounts

Status: **PROPOSAL** (design chat to decide; no code before the yes). Planned for 1.6.0.
Owner of the work: session A. Written 2026-12-20.

## 1. The question

Customers ask for three more ways to sign in: their **LDAP / Active Directory**, their **SAML 2.0** login system,
and **local accounts** (a user name and password, for a customer with no login system of its own). platform-core
today supports OIDC only: `IdentityProviderType` names `SAML` and `LDAP_AD`, and `idn_login_connection` accepts
them, but nothing signs anyone in with them; the test sign-in refuses any type but OIDC.

The sign-in of the apps is **frozen**: changed only for a demonstrated regression, on the owner's word. This note
says how the three methods can come without reopening it, and which small parts would need the owner's word anyway.

## 2. What is frozen, and what that fixes

As the first app runs it (all on platform-core's identity modules):

- The browser signs in with **OIDC Authorization Code + PKCE** against **one** issuer configured for the
  installation; the app keeps no server session (stateless JWT resource server, deny by default).
- Each request carries a JWT. The app checks issuer and audience (`RequiredAudienceValidator`), normalises it
  (`OidcJwtIdentityNormalizer` → `AuthenticatedIdentity`), and admits the person to an entity from the connection key
  (provider ID, issuer, audience), the ACTIVE `idn_login_connection` and the group grants (`EntityMembershipResolver`,
  `PlatformGroupAuthorization`).
- IT changes the sign-in through drafts, a test sign-in, activate and roll back (`LoginConnections`); the IT Admin
  screen has OIDC fields only.
- The agreed login design of the apps: **the product trusts exactly one login system and speaks only OIDC to it.**
  "Trust many login systems directly" was considered and rejected. Customers with no modern login system, or who
  want password accounts, go through a **hub**: Keycloak with one Organization per customer, each Organization linked
  to that customer's OIDC, SAML or LDAP/AD system, email-first routing, hub accounts with set-your-own-password links,
  and a staff space with mandatory multi-factor. The hub's proof of concept (three customers, eight checks) is not
  done yet.

So the fixed points are: one issuer, OIDC + PKCE in the browser, JWT on every call, admission by connection key and
group grants. Anything that keeps those keeps the frozen sign-in.

## 3. Three ways to add the methods

| | A. Behind the hub (recommended) | B. A small OIDC issuer of our own | C. Directly in each app |
|---|---|---|---|
| How | The hub (Keycloak) speaks SAML and LDAP to the customer's system and keeps the local accounts; the app still sees one OIDC issuer | A new platform service: SAML / LDAP / passwords on one side, an OIDC issuer (code + PKCE, JWKS) on the other | Spring Security's SAML login and LDAP bind inside the app, with a server session |
| Frozen sign-in | **Untouched** in the browser and on each call; the admin screen and the test sign-in need the owner's word (section 6) | Untouched in the browser and on each call | **Reopened**: a second sign-in path, sessions next to JWTs, the one-issuer rule broken |
| Who keeps passwords | The hub (hashing, reset, lock-out, multi-factor: Keycloak's own) | We do: a password store, reset mails, lock-out, multi-factor, all ours to get right | The app |
| New libraries in our build | None at run time (section 5) | Spring Authorization Server, OpenSAML (not on Maven Central), an LDAP client | OpenSAML (not on Maven Central) in every app, an LDAP client |
| Customers with only OIDC (the first customer) | Unchanged: direct, no hub | Unchanged | Unchanged |
| Size | Medium: set-up and checks around the hub | Large: an identity provider, security-critical | Medium, but in every app, and against the agreed design |

**Recommendation: A.** It is the agreed login design, it leaves every frozen path as it is, and the hard parts
(SAML signatures and encryption, LDAP referrals, password storage and reset, multi-factor) are done by a mature
identity server (Keycloak, Apache-2.0) rather than by us. B rebuilds that server; C contradicts the design and
reopens the frozen sign-in in every app.

The cost of A: a customer who wants SAML, LDAP or local accounts **runs the hub** (on premises next to the app, or
our hosted one). Section 7 asks whether that is acceptable for on-premises customers.

## 4. What platform-core builds under A

platform-core does not sign anyone in with SAML or LDAP itself. It sets up the hub, checks the customer's system
before it is used, and admits the person the hub vouches for. In order:

1. **Hub proof of concept** (the agreed §13 of the login design, first): a throwaway Keycloak in a test container
   (never the owner's protected development Keycloak), three made-up customers (OIDC stand-in, SAML with two entities, hub
   accounts), the eight checks. If Keycloak Organizations cannot do it cleanly, this note is revisited before anything
   else is built.
2. **Hub mode in the setup command** (`setup.md` decision 9: after the proof of concept). Per customer: the
   Organization, its link to the customer's system (an OIDC or SAML identity provider, or an LDAP user federation),
   the group mapper, through the Keycloak admin REST API. Broker and bind secrets are read from the key service's
   secret store and written through the admin API; they are never in a file, a log or the plan output. Plan / apply,
   one line per change, as today.
3. **Test sign-in per type** (`signin`, beside `OidcTestSignIn`), so IT sees a problem before switching:
   - **SAML:** fetch or read the customer's metadata; check the signature on it when signed, the signing
     certificate's dates, the entity ID, the single sign-on address (https), and that the attribute named for groups
     is offered. XML signatures with the JDK's own `javax.xml.crypto` (no new library); external entities off.
   - **LDAP / AD:** connect with LDAPS or StartTLS (plain LDAP only on this machine under a development licence, as
     for http issuers today), host name checked, bind with the service account, find one test user by the configured
     filter, read their groups (AD `memberOf`, nested groups only when asked for). The JDK's own LDAP client (JNDI)
     is enough; UnboundID only if JNDI's limits bite (section 5).
   - Same rules as today: `IDN_TEST_*` codes, nothing secret or personal in the report, a draft needs a passing test
     with the exact version before it is switched on.
4. **Customer-first admission for the hub's token.** The hub is one issuer for many customers, so the group alone
   must never decide (the login design says so). The token names the Organization (its exact claim is still
   unconfirmed; the proof of concept settles it); platform-core maps Organization →
   customer through a registry (`idn_` table, new schema version) and admits only within that customer. Customers on a
   direct OIDC connection are not affected. This is the one change to the admission code, behind a new connection
   type, the old path unchanged.
5. **Local accounts = hub accounts.** platform-core asks the hub to create the user and send the set-your-own-password
   link (Keycloak's "execute actions" e-mail); a temporary password only for a user without e-mail, shown once. We
   never see or store a password. Multi-factor (one-time codes) is the hub's, required for the staff space and
   optional per customer.
6. `IdentityProviderType` keeps its three names; the stored connection says what is **behind** the hub, so the IT
   screen and the test can show it.

New codes: `IDN_TEST_SAML_*`, `IDN_TEST_LDAP_*`, `SETUP_HUB_*`, all `PlatformCode`s with message, cause and fix.

## 5. Libraries and licences (checked 2026-12-20)

| Need | Choice | Licence | Notes |
|---|---|---|---|
| The hub | Keycloak 26.8 (a server, not a jar of ours) | Apache-2.0 | already the apps' development login system |
| LDAP test (A) | the JDK's JNDI LDAP client | part of the JDK | LDAPS host name check on by default; SSL connections are not pooled unless a JVM-wide property says so (fine for a test) |
| LDAP, if JNDI is not enough | `com.unboundid:unboundid-ldapsdk` 7.0.7 (Spring Boot 4.2 manages it) | Apache-2.0 (one of four offered) | Maven Central |
| SAML metadata test (A) | the JDK's `javax.xml.crypto` | part of the JDK | no OpenSAML needed for checking metadata |
| SAML login (B or C only) | `spring-security-saml2-service-provider` 7.2.1 + OpenSAML 5.2.3 | Apache-2.0 | **OpenSAML is published only in the Shibboleth repository**, not on Maven Central: every app would need that repository |
| Passwords (B or C only) | bcrypt / PBKDF2 in Spring Security; Argon2id needs Bouncy Castle 1.87 (MIT) | | NIST SP 800-63B-4 rules: 15+ characters as the only factor, no composition rules, blocklist check, lock after at most 100 failures |
| One-time codes (B or C only) | RFC 6238 written ourselves (about 50 lines on `javax.crypto.Mac`) | | each code accepted once, rate limited |

Under A, nothing new reaches an app's classpath.

## 6. What still touches frozen parts (needs the owner's word under A)

- The **IT Admin screen** of each app shows OIDC fields only; a customer behind the hub needs it to show the type
  behind the hub and the SAML / LDAP test results. The browser sign-in and the token check stay as they are.
- The app's **test sign-in** refuses any type but OIDC (`IDN_VALUES_INVALID`); it would call the new tests.
- The **token** from the hub carries the Organization claim; the app's claim settings gain one name.
- The **emergency admin** (approved for on premises, not built): see question (c).

## 7. QUESTIONS (design chat)

- (a) **A, behind the hub?** Recommendation: yes. B and C stay written down here as the alternatives.
- (b) **On-premises customers who want SAML, LDAP or local accounts run the hub** next to the app (we ship its
  set-up). Acceptable? The alternative is B for them only.
- (c) **The on-premises emergency admin** (one local admin, off by default, switched on by a server command,
  time-limited, audited). Under A it can be a hub account in a locked-down Organization; without a hub it needs a
  second issuer the app trusts while it is switched on, which touches the frozen token check. Recommendation: the hub
  account, and no second issuer.
- (d) **Order:** the hub proof of concept first (item 4.1), its result to you before items 4.2–4.6. Yes?

No code, schema, version or library was added for this note.
