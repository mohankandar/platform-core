# Proof 3: session serialisation (sign-in design, section 28.6)

Question: can Spring Session JDBC keep the signed-in session in PostgreSQL as JSON through Spring Security's own
Jackson 3 support, with only allow-listed types read back and no Java serialisation anywhere?

Run: `mvn -B test` (one throwaway PostgreSQL container through Testcontainers). Throwaway code, never merged.

Stack: Spring Boot 4.2.0, Spring Session 4.2.0, Spring Security 7.2.0, Jackson 3.1.8.

What it shows (`SessionSerialisationProofTest`):

1. `SecurityContextImpl` with our own principal (connection, subject, tenant, permanent group IDs, time; no token,
   no claims), a CSRF token and a plain number round-trip; the stored bytes are JSON; the principal-name index finds
   the session by person (for revocation, proof 6).
2. The OIDC pre-login `OAuth2AuthorizationRequest` round-trips (state and registration ID).
3. A crafted row naming another class where an `Authentication` is expected is refused; the class is never made.
4. A crafted row naming a gadget class at an untyped place (`proof.Gadget`, `java.net.URL`,
   `BadAttributeValueExpException`, `PropertyPathFactoryBean`) is refused by the allow-list; nothing is made.
5. Java-serialised bytes (0xACED) are refused before any parsing; Java deserialisation never runs.

Wiring: `JsonSessionConversion` — `SecurityJacksonModules.getModules(loader, validator)` with our principal added
to the allow-list, set on `JdbcIndexedSessionRepository.setConversionService`. No fork, no custom repository.

Findings for the design:

- The allow-list also refuses JDK-internal collection classes (`List.of`'s `ImmutableCollections$List12`): our
  principal must hold plain `ArrayList` / unmodifiable views. A unit test per principal type is needed.
- Our own guard must not judge JSON by its first byte (a bare number is valid JSON); refuse only the 0xACED magic
  and leave the rest to Jackson.
- Default typing writes class names into the row (`@class`): renaming a principal class makes existing sessions
  unreadable, which means sign-in again. Acceptable; release notes must say so.
