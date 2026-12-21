# Proof 5: browser vs machine separation (sign-in design, section 28.6)

**Outcome: PROVEN.** About 0.15 of the 1.5-day time box. Throwaway: never merged, never released.

**Run:** `mvn -B test` in this folder, with Boot 4.2.0, Spring Security 7.2.0 and Java 21. No container, no network.
Made-up keys and tokens are created at run time.

## What was built (`src/test/java/proof/ProofApp.java`)

The split uses only `securityMatcher` and `@Order`: four `SecurityFilterChain` beans, with no custom dispatch and no
copied or replaced Spring class.

| # | Chain | Matcher | What it accepts |
|---|---|---|---|
| 1 | public sign-in | `/sign-in/**`, `/actuator/health` (+ `/liveness`, `/readiness`) | anyone. The stand-in callback makes the session; the real OIDC callback is proof 1 |
| 2 | machine | `/api/machine/**` | bearer access tokens only (resource server, JWT). Stateless, and never reads or makes a session. A token must carry the API audience and must not be an ID token (`nonce`, `at_hash`, `c_hash`) or issued for the web client (`aud` or `azp`) |
| 3 | browser | `/api/**`, `/app/**` | the session only. A request with a bearer token (header in any case, or `access_token` parameter) is refused with 401 **even beside a valid session**. CSRF `spa()` is on |
| 4 | everything else | any request | denied, the actuator included. Only the container's ERROR forward is let through; a direct `/error` is denied |

## Evidence (`SeparationProofTest`, 10 of 10 green, over a real port with raw HTTP/1.1)

- **Browser routes:**
  - the session opens them;
  - a valid machine token is refused alone, beside a valid session, with a lower-case scheme, and as a query
    parameter;
  - no session, a made-up session ID, or Basic gives 401;
  - POST without the CSRF token gives 403, and with it 200.
- **Machine routes:**
  - the token opens them, and no `Set-Cookie` session is ever made (GET and POST);
  - a valid session cookie alone gives 401;
  - with a cookie and a token, the token decides and the person's session never reaches the request;
  - 401 for each of: an ID token (nonce, aud web client), an ID token for the API audience, `at_hash`, aud API plus
    web client, `azp` web client, another audience, another issuer, expired, another key, `alg: none`, nothing,
    Basic.
- **Deny by default:** `/internal/debug` (a route added outside every prefix), `/actuator`, `env`, `beans`, `info`,
  `mappings`, `configprops`, `loggers`, `/error`, `/`, `/index.html`, `/favicon.ico` and an unknown path are denied
  anonymously, with the session and with the token. `/actuator/health` answers without details.
- **Path tricks** (`..`, `%2e%2e`, `%2F`, `;`, `//`, case, `;jsessionid=`, `./`) aimed from one chain at another or
  at the actuator: none reaches the other side. Each gives 400 (the firewall), 401/403 or 404, with no protected body.
- **Every handler mapping:** the test reads every `HandlerMapping` bean (method mappings, URL mappings and router
  functions) and fails on any kind it can't list. For each route it checks:
  - which chain matches, against the test's own statement of the split;
  - that an anonymous request is denied;
  - that a session does not open a machine route;
  - that a token does not open a browser route;
  - that the catch-all lets nothing through.

  24 routes were listed: the app's own, the actuator's, `/error`, and static resources (`/**`, `/webjars/**`).

## The tests catch a broken split (each change made, run, then reverted)

| Change | Red tests |
|---|---|
| M1: browser chain without the bearer refusal | 2 (token beside a session; the route list) |
| M2: the catch-all permits instead of denying | 2 (deny-by-default; the route list) |
| M3: machine chain without the access-token rule | 1 (ID tokens and web-client tokens) |
| M4: browser chain ordered before the machine chain | 5 |
| M5: machine chain without the explicit request-attribute context store | 0: `STATELESS` alone already keeps the session out. The explicit store is a second guard |
| M6: M5 plus session policy `ALWAYS` on the machine chain | 4 (the cookie counts, a session is made, the route list, path tricks) |

## Findings for the implementation

1. **The order of the chains is a security property.** `/api/**` also matches `/api/machine/**`, so the machine
   chain must come first (M4). The route-list test is the guard. Keep it in the real module, so a new route or a new
   kind of handler mapping fails the build until it is placed in a chain.
2. **The machine chain is stateless, and its context store is the request attribute.** One of the two is enough
   today (M5); keep both. A session policy other than `STATELESS` on that chain must fail review (M6).
3. **The bearer refusal on browser routes is our one small filter.** Without it, a token beside a valid session
   would fall back to the session (M1). It is about 10 lines and needs no Spring change.
4. **`/actuator/health` (and liveness and readiness, when enabled) are the only open actuator paths.** Everything
   else under `/actuator` falls to the catch-all. `/actuator/health/**` is denied, so group details stay closed.
5. **Not covered here:**
   - Spring Session JDBC and the `__Host-` cookie (proofs 2 and 4);
   - the real OIDC callback (proof 1);
   - a person's token on machine routes (`IDN_PUSH_NOT_MACHINE`, `PushCaller`), which is unchanged and already
     tested in platform-identity;
   - CORS, which is not configured: same origin only.
