# Proof 1: OIDC Authorization Code + PKCE on the server (sign-in design, section 28.6)

Question: does Spring Security 7.2's own `oauth2Login` (Boot 4.2) do Authorization Code + PKCE S256 + `nonce` with
registrations from the database and the issuer calls through platform-outbound, without replacing or copying
Spring's login or code-exchange filters?

Run: `mvn -B test` (one throwaway PostgreSQL by Testcontainers; a made-up issuer on 127.0.0.1). Throwaway code,
never merged. Uses released platform-outbound 1.4.0.

Result: **proven**, 7/7 (`OidcPkceProofTest`):

1. The authorize request carries `code_challenge_method=S256`, `code_challenge`, `nonce`, `state` and the exact
   redirect URI; the issuer checked the verifier at the token request.
2. The pre-login session holds the OIDC request only; it signs nobody in; sign-in gives a new session ID holding
   only the security context.
3. Registrations are read from `login_connection` when used: one added at run time works without restart; one
   switched off no longer starts a sign-in.
4. JWKS and the token request both go through `Outbound` (address guard, no redirects, size limit, timeouts).
5. Refused: wrong `nonce` (`invalid_nonce`), ID token signed with another key (`invalid_id_token`), callback in
   another browser (`authorization_request_not_found`), callback on another connection's path
   (`connection_mismatch`, ours), `iss` of another issuer (`iss_mismatch`, ours). In the last two the code is never
   sent to any token endpoint, and the stored request is removed (single use).

What we write (all additive, no Spring filter copied or replaced):

- `ClientRegistrationRepository` over the connection table (a lambda; a short cache in R1).
- `JwtDecoderFactory<ClientRegistration>` bean: `NimbusJwtDecoder.withJwkSource` over Outbound, Spring's ID-token
  claim converter and `OidcIdTokenValidator` with 60 s skew.
- `OutboundRequestFactory`: Spring's RestClient over Outbound, for Spring's own token client.
- `CallbackConnectionCheck`: one filter before Spring's callback filter.
- `OAuth2AuthorizationRequestCustomizers.withPkce()` and `NullRequestCache` (configuration).

Findings for the design:

- **Spring Security 7.2 alone accepts a callback on another connection's path**: it takes the connection stored
  with `state`, exchanges the code there and signs in (seen: 302 to `/`, private page 200). It has no RFC 9207
  `iss` check either. Section 10's rule (E C2) is therefore our filter, required, with its tests: about 0.5 day in C4.
- Spring's request cache puts `SPRING_SECURITY_SAVED_REQUEST` in the pre-login session; R1 sets `NullRequestCache`.
- An unknown or switched-off connection makes Spring's resolver throw (500); R1 needs a clear refusal page and code.
- Boot's default keeps the access token in an in-memory authorized-client service; R1 sets one that keeps nothing
  (sign-in needs only the ID token).
- Not covered here: `private_key_jwt`, RP-initiated logout, a real Entra or Okta tenant (proof 7), Spring Session
  JDBC (proof 2), `__Host-` cookie and HTTPS.
