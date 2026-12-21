# Proof 4: session IDs protected at rest (sign-in design, section 28.6)

Question: can the session table hold only a SHA-256 of the session ID through Spring Session's supported extension
points, without a copied or forked repository?

Run: `mvn -B test` (one throwaway PostgreSQL by Testcontainers). Throwaway code, never merged.
Stack: Boot 4.2.0, Spring Session JDBC 4.2.0, PostgreSQL 17 (`sha256()` needs PostgreSQL 11 or later).

Result: **proven**, 5/5 (`HashedIdProofTest`, end to end through Boot's session filter and real cookies):

1. The table holds `sha256(id)` only; the raw ID is in no column and no attribute; the session is found again on
   every request and the cookie is never rewritten.
2. A cookie made from the stored value opens nothing (a fresh session).
3. Sign-in (`changeSessionId`) stores the new ID's hash and removes the old one; the old ID opens nothing.
4. Revocation by person still works: the list by person is keyed by the stored hashes (the raw ID is not
   recoverable, by design); a listed session can be saved without being hashed twice, and deleted.
5. Spring's own purge by expiry is unchanged.

How (`HashedIdApp`): one `SessionRepositoryCustomizer<JdbcIndexedSessionRepository>` bean (Boot's extension point)
setting four of the repository's queries (create, get, update, delete); list-by-person and purge keep Spring's own.
The lookup hashes the presented ID in SQL and returns the presented ID as `SESSION_ID`, through a one-parameter CTE,
so the parameter order Spring binds is unchanged. Schema: Spring's own with `SESSION_ID VARCHAR(64)`, made by our
schema step.

Findings for the design:

- The four queries are our text of Spring's SQL: a Spring Session upgrade that changes its queries or columns
  needs a re-check. R1 pins it with a test that compares Spring's default query constants with the ones the
  customizer started from (about 0.5 day in C3).
- Update and delete take a 64-hex value as already stored (for sessions from the list by person). The session ID
  generator must never produce 64 lowercase hex: Spring's UUID does not; a longer generator must use another
  alphabet or length (base64url is fine).
- Unsalted SHA-256 is right here: the ID is random (UUID: 122 bits), so there is nothing to guess.
- Not covered: Spring Security's concurrent-session registry over the hashed list (expected to work through the
  same save path; tested in C3), two app instances (proof 2).
