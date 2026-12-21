# PC-D-SIGNIN-TESTS: SAML and LDAP test sign-ins (report)

Queue item PC-D-TEST-SIGNIN, shape by A; the design chat agreed to UnboundID in test scope and to the socket port.

## What was built

**`platform-identity-core`, package `signin`**: neither test is wired into `LoginConnections` or setup.

- `SamlTestSignIn` over `SamlTarget`. The metadata comes from its address, through the existing `IssuerFetch` (https;
  http only for a local test issuer on loopback), or as bytes IT uploaded. The checks, in order:
  1. Size (1 MiB) and safe parsing: no DOCTYPE, no entities, no XInclude, nothing fetched, parser errors never printed.
  2. One `EntityDescriptor` with exactly one `IDPSSODescriptor`, and an exactly matching `entityID`.
  3. At least one signing `KeyDescriptor` certificate within its dates.
  4. The signature.
  5. An https `SingleSignOnService` with HTTP-POST or HTTP-Redirect.
  6. Whether the groups attribute is listed.

  The signature check:
  - It accepts only one `Signature`, a child of the root, with one reference: `""` or `#<root ID>`.
  - It allows only RSA-SHA256/384/512, ECDSA-SHA256/384/512 and RSA-PSS, digests SHA-256/384/512, and the enveloped and
    c14n transforms.
  - It runs with `secureValidation` on.
  - With a pin, the key is the certificate whose SHA-256 is the pin. Without one, it is the certificate the signature
    carries, and the pass has the note `SIGNED_BY_ITSELF`.
  - A pin on unsigned metadata fails.

  Notes on a pass: `UNSIGNED`, `SIGNED_BY_ITSELF`, `GROUPS_ATTRIBUTE_NOT_LISTED`. A missing groups attribute is a
  note, not a failure: many IdPs send attributes they do not list.
- `LdapTestSignIn` over `LdapTarget`.
  - **Security:** ldaps, or StartTLS. Plain is allowed only on loopback with `localTest`; otherwise it is refused
    before any connection. An empty password is refused, since it would be an anonymous bind.
  - **Bind:** the bind DN, then exactly one user for a filter with one `{0}`. JNDI escapes the test user.
  - **Groups:** by attribute or by a search with `{0}` = the user's DN. Nested groups only when asked, at most 10
    levels and 1000 groups.
  - **Connection:** JNDI, with the sockets only from the new port `DirectorySockets`, through
    `java.naming.ldap.factory.socket` = `signin.internal.DirectorySocketFactory`. The call's settings reach it in a
    thread-local, set only while the context opens, and it refuses outside that.
  - **Our own TLS:** on the configured name (`LDAPS` endpoint identification, TLS 1.2/1.3), with the handshake bounded
    by the read timeout, for ldaps and for StartTLS's `negotiate`.
  - **Other settings:** referrals `ignore`, no connection pool, read timeout 15 s, connect 10 s.
  - **The password:** cloned for the bind and wiped after. The caller's array is left as it is.
  - **Reports** hold counts only.
- `TestReport.Code`: six `IDN_TEST_SAML_*` codes and eight `IDN_TEST_LDAP_*`. That is one more than A's list:
  **`IDN_TEST_LDAP_GROUPS_UNREADABLE`**, for a group read that fails. Without it that failure would have to pass as
  another code. Texts are in `TestReport.Code.codes.properties`, and the catalogue is regenerated. `TestReport.reason`
  now also holds the pass notes.

**`platform-identity-spring`**:
- `IdentityDirectorySocketsAutoConfiguration`: `DirectorySockets` (package-private `OutboundDirectorySockets`) over
  `ProxyTunnel.open(installation, secrets, host, port, timeout)`, with the trust from `TrustBundle`. Built when the
  `Installation` bean is there.
- `IdentityTestSignInsAutoConfiguration`: the beans `SamlTestSignIn` (on the `IssuerFetch`) and `LdapTestSignIn` (on
  `DirectorySockets`). Both back off for the app's own.

**Docs**: `docs/install/identity.md` section 6 (the checks, notes and codes for both), CLAUDE.md rows, 1.4.0 release
notes, the API record.

## Tests (made-up names only)

- `SamlTestSignInTest`, 25 tests. Metadata is built and signed in the test with the JDK's `XMLSignature`, with
  keytool certificates. Covered:
  - a pass unsigned, signed and pinned (with colons and upper case);
  - fetched with the size limit, and http only for a local test on loopback;
  - a certificate rollover;
  - the groups note;
  - unreachable and HTTP status;
  - not metadata, and EntitiesDescriptor;
  - DOCTYPE with an external entity, refused and the file never read;
  - over the size limit;
  - entity ID mismatch;
  - no certificate, expired, not yet valid;
  - SSO not https, and none at all;
  - changed after signing, another signer than the pin, a pin with unsigned metadata, SHA-1, and a reference to an
    inner element (wrapping);
  - a reference by the root's ID;
  - nothing of the certificate or addresses in reports;
  - the target's checks.
- `LdapTestSignInTest`, 18 tests against UnboundID 7.0.7 in memory on 127.0.0.1 (test scope only). It has ldaps,
  StartTLS and plain listeners, and the port maps the configured name to the listener and records every connection.
  Covered:
  - ldaps pass, with one connection to the configured name;
  - StartTLS, proven on the wire: a recording socket sees the StartTLS OID in the clear and never the bind DN,
    password or user;
  - groups by search, nested by attribute and by search (2 → 4), no groups (note);
  - plain only on loopback for a local test, plain elsewhere refused before connecting;
  - a server without StartTLS;
  - a certificate for another name and an untrusted one, over both StartTLS and ldaps;
  - a wrong and an empty password;
  - no user, two users;
  - `*` and a filter injection escaped;
  - a referral not followed;
  - a refusal by the rules, with its reason, and a connection refused;
  - a server that never answers (timeout under 5 s);
  - nothing secret or named in any report or `toString`;
  - the target's checks.
- `TestSignInsWiringTest`, 3 tests: under `platform.outbound.installation` both sign-ins exist, and cloud metadata
  (169.254.169.254) is `OUT_ADDRESS_BLOCKED` for LDAP and for SAML; the app's own beans win; without outbound
  settings nothing is built.

Local: identity-core 148 + 18 (2 skipped, see below), identity-spring 6, catalogue 13, app-check 5. On this laptop the
antivirus re-signs TLS that starts with the first byte on 127.0.0.1 (ldaps), not StartTLS. So the two ldaps-only
checks skip here (`needsUnchangedTls`, detected as the mail tests do) and run on CI. Every other LDAP check runs over
StartTLS everywhere.

## Choices to look at

- Nested groups are walked level by level, not through AD's in-chain rule (`1.2.840.113556.1.4.1941`). The walk
  works on every directory and can be tested in memory, but it is slower on a large AD. The in-chain rule could
  become an option later.
- JNDI is driven through its socket-factory class name, because that is the only way to give it our sockets. JNDI's
  own connect timeout is never set: it would resolve the name itself. Our port has the connect timeout instead.
- `DirectorySockets.Refused` carries any outbound code (`OUT_CANT_CONNECT` too), shown as `IDN_TEST_LDAP_UNREACHABLE`
  with that reason. `OUT_TIMEOUT` becomes `IDN_TEST_LDAP_TIMEOUT`.
- The signing certificate of the metadata (the pinned one) is not checked for its dates; the IdP's signing
  certificates are.

## Not done here

- Wiring into the login-connection drafts (`LoginConnections`) and setup: not part of this item.
- No end-to-end test through a real proxy for LDAP. `ProxyTunnel` has its own tests (PC-D-PROXY-TUNNEL), and this
  module only calls it.
