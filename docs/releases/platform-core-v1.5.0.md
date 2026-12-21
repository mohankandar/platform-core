# platform-core 1.5.0

**Not released yet.** Notes collected while the round is open.

**Requires Spring Boot 4.2 and Java 21.** A minor release on 1.4.0.

**No other product's name or behaviour in code.**

## Also changed

- `platform-identity-core`, `-spring`: test sign-ins for SAML and LDAP login systems, `SamlTestSignIn` (metadata from its
  address or a file: entity ID, signing certificates in their dates, the signature against a pinned certificate, an https
  single sign-on address, the groups attribute) and `LdapTestSignIn` (ldaps or StartTLS on the configured name, bind,
  exactly one user, the groups counted), with `IDN_TEST_SAML_*` and `IDN_TEST_LDAP_*` codes. LDAP connects through the new
  port `DirectorySockets`; identity-spring builds it, and both test sign-ins, on `platform.outbound.*`. Not yet part of the
  login-connection drafts. `docs/install/identity.md` section 6.
- Build only: UnboundID LDAP SDK 7.0.7 (Apache 2.0) in identity-core's tests only.
