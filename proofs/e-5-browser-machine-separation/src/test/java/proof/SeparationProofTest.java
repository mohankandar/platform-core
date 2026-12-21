package proof;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.function.support.RouterFunctionMapping;
import org.springframework.web.servlet.handler.AbstractHandlerMethodMapping;
import org.springframework.web.servlet.handler.AbstractUrlHandlerMapping;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@SpringBootTest(classes = ProofApp.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.endpoints.web.exposure.include=health,info,env,beans,mappings,configprops,loggers",
        "management.endpoint.health.show-details=never",
        "spring.main.banner-mode=off"})
class SeparationProofTest {
    private static final String SESSION = "JSESSIONID";

    @Autowired
    Environment env;
    @Autowired
    ApplicationContext context;

    private int port;

    @BeforeEach
    void port() {
        port = Integer.parseInt(env.getProperty("local.server.port"));
    }

    private Raw.Answer send(String method, String target, String... headers) throws Exception {
        return Raw.send(port, method, target, headers);
    }

    private String signIn(String person) throws Exception {
        Raw.Answer a = send("GET", "/sign-in/test-callback?person=" + person);
        assertEquals(204, a.status(), "stand-in callback");
        return a.setCookie(SESSION).orElseThrow(() -> new AssertionError("no session cookie"));
    }

    private static String cookie(String session) {
        return "Cookie: " + SESSION + "=" + session;
    }

    private static String bearer(String token) {
        return "Authorization: Bearer " + token;
    }

    // ---- the browser chain ------------------------------------------------------------------------------------

    @Test
    void theSessionOpensBrowserRoutes() throws Exception {
        String s = signIn("alice");
        Raw.Answer a = send("GET", "/api/cases", cookie(s));
        assertEquals(200, a.status());
        assertTrue(a.body().contains("cases for alice"));
        assertEquals(200, send("GET", "/app/home", cookie(s)).status());
    }

    @Test
    void aBearerTokenIsRefusedOnBrowserRoutesEvenWithAValidSession() throws Exception {
        String s = signIn("alice");
        String t = TestKeys.machineToken();
        assertEquals(200, send("GET", "/api/machine/status", bearer(t)).status(), "control: the token is valid");
        assertEquals(401, send("GET", "/api/cases", bearer(t)).status(), "token alone");
        assertEquals(401, send("GET", "/api/cases", bearer(t), cookie(s)).status(), "token beside a valid session");
        assertEquals(401, send("GET", "/api/cases", "Authorization: bearer " + t).status(), "lower-case scheme");
        assertEquals(401, send("GET", "/api/cases?access_token=" + t).status(), "token as a query parameter");
    }

    @Test
    void browserRoutesWithoutASessionAreRefused() throws Exception {
        assertEquals(401, send("GET", "/api/cases").status());
        assertEquals(401, send("GET", "/api/cases", cookie("made-up-session-id")).status());
        assertEquals(401, send("GET", "/api/cases", "Authorization: Basic YWxpY2U6c2VjcmV0").status());
    }

    @Test
    void aStateChangeNeedsTheCsrfToken() throws Exception {
        String s = signIn("alice");
        assertEquals(403, send("POST", "/api/cases", cookie(s)).status(), "no CSRF token");
        Raw.Answer read = send("GET", "/api/cases", cookie(s));
        String xsrf = read.setCookie("XSRF-TOKEN").orElseThrow(() -> new AssertionError("no XSRF-TOKEN cookie"));
        Raw.Answer post = send("POST", "/api/cases", "Cookie: " + SESSION + "=" + s + "; XSRF-TOKEN=" + xsrf,
                "X-XSRF-TOKEN: " + xsrf);
        assertEquals(200, post.status());
        assertTrue(post.body().contains("created by alice"));
    }

    // ---- the machine chain ------------------------------------------------------------------------------------

    @Test
    void aMachineTokenOpensMachineRoutesAndNoSessionIsMade() throws Exception {
        Raw.Answer a = send("GET", "/api/machine/status", bearer(TestKeys.machineToken()));
        assertEquals(200, a.status());
        assertTrue(a.body().contains("machine loan-system"));
        assertTrue(a.setCookie(SESSION).isEmpty(), "the machine chain made a session");
        Raw.Answer post = send("POST", "/api/machine/intake", bearer(TestKeys.machineToken()));
        assertEquals(200, post.status(), "machine routes need no CSRF token: no cookie counts there");
        assertTrue(post.setCookie(SESSION).isEmpty());
    }

    @Test
    void aSessionCookieCountsForNothingOnMachineRoutes() throws Exception {
        String s = signIn("alice");
        assertEquals(200, send("GET", "/api/cases", cookie(s)).status(), "control: the session is valid");
        assertEquals(401, send("GET", "/api/machine/status", cookie(s)).status());
        assertEquals(401, send("POST", "/api/machine/intake", cookie(s)).status());
        Raw.Answer both = send("GET", "/api/machine/status", cookie(s), bearer(TestKeys.machineToken()));
        assertEquals(200, both.status(), "with a token as well, the token decides");
        assertTrue(both.body().contains("machine loan-system"), "the person's session leaked into the machine chain");
    }

    @Test
    void idTokensAndTokensForTheWebClientAreRefusedOnMachineRoutes() throws Exception {
        Map<String, String> refused = Map.of(
                "ID token (nonce, aud web client)", TestKeys.token(TestKeys.ISSUER_KEYS, c -> c
                        .audience(ProofApp.WEB_CLIENT_ID).claim("nonce", "n-0S6_WzA2Mj").claim("azp", ProofApp.WEB_CLIENT_ID)),
                "ID token for the API audience (nonce)", TestKeys.token(TestKeys.ISSUER_KEYS, c -> c.claim("nonce", "n1")),
                "ID token (at_hash)", TestKeys.token(TestKeys.ISSUER_KEYS, c -> c.claim("at_hash", "HK6E_P6Dh8Y93mRNtsDB1Q")),
                "aud API and web client", TestKeys.token(TestKeys.ISSUER_KEYS, c -> c
                        .audience(List.of(ProofApp.MACHINE_AUDIENCE, ProofApp.WEB_CLIENT_ID))),
                "azp web client", TestKeys.token(TestKeys.ISSUER_KEYS, c -> c.claim("azp", ProofApp.WEB_CLIENT_ID)),
                "another audience", TestKeys.token(TestKeys.ISSUER_KEYS, c -> c.audience("other-api")),
                "another issuer", TestKeys.token(TestKeys.ISSUER_KEYS, c -> c.issuer("https://other.example.test/x")),
                "expired", TestKeys.token(TestKeys.ISSUER_KEYS, c -> c
                        .expirationTime(Date.from(Instant.now().minusSeconds(600)))),
                "another key", TestKeys.token(TestKeys.OTHER_KEYS, c -> { }),
                "alg none", TestKeys.unsignedToken());
        for (var e : refused.entrySet()) {
            assertEquals(401, send("GET", "/api/machine/status", bearer(e.getValue())).status(), e.getKey());
        }
        assertEquals(401, send("GET", "/api/machine/status").status(), "nothing");
        assertEquals(401, send("GET", "/api/machine/status", "Authorization: Basic bG9hbjpzZWNyZXQ=").status(), "Basic");
    }

    // ---- deny by default --------------------------------------------------------------------------------------

    @Test
    void routesOutsideEveryPrefixAndTheActuatorAreDenied() throws Exception {
        String s = signIn("alice");
        String t = TestKeys.machineToken();
        for (String path : List.of("/internal/debug", "/actuator", "/actuator/env", "/actuator/beans",
                "/actuator/info", "/actuator/mappings", "/actuator/configprops", "/actuator/loggers", "/error",
                "/", "/index.html", "/favicon.ico", "/nothing-here")) {
            for (String[] who : List.of(new String[0], new String[]{cookie(s)}, new String[]{bearer(t)})) {
                Raw.Answer a = send("GET", path, who);
                assertTrue(a.denied(), path + " " + List.of(who).size() + " -> " + a.status());
            }
        }
        Raw.Answer health = send("GET", "/actuator/health");
        assertEquals(200, health.status(), "health stays open for the load balancer");
        assertFalse(health.body().contains("components"), "health shows no details");
    }

    // ---- requests shaped to cross from one chain to another -----------------------------------------------------

    @Test
    void pathTricksNeverCrossChains() throws Exception {
        String s = signIn("alice");
        String t = TestKeys.machineToken();
        List<String> towardsBrowser = List.of("/api/machine/../cases", "/api/machine/%2e%2e/cases",
                "/api/machine/..%2Fcases", "/api/machine%2F..%2Fcases", "/api/machine/;/../cases",
                "/api/machine/status/../../cases", "//api/cases", "/api/machine/./../cases");
        for (String p : towardsBrowser) {
            Raw.Answer a = send("GET", p, bearer(t));
            assertTrue(a.refusedOrDenied() && !a.body().contains("cases for"), "token to " + p + " -> " + a.status());
        }
        List<String> towardsMachine = List.of("/api/cases/../machine/status", "/api/%6Dachine/status",
                "/api/MACHINE/status", "/API/machine/status", "/api/machine;x=y/status", "/api//machine/status",
                "/app/../api/machine/status", "/api/machine/status;jsessionid=" + s, "/api/cases/..%2Fmachine/status");
        for (String p : towardsMachine) {
            Raw.Answer a = send("GET", p, cookie(s));
            assertTrue(a.refusedOrDenied() && !a.body().contains("machine "), "session to " + p + " -> " + a.status());
        }
        List<String> towardsActuator = List.of("/sign-in/../actuator/env", "/actuator/health/../env",
                "/actuator/health;/../env", "/actuator/health%2F..%2Fenv", "/actuator/health/x/../../env");
        for (String p : towardsActuator) {
            Raw.Answer a = send("GET", p);
            assertTrue(a.refusedOrDenied() && !a.body().contains("propertySources"), p + " -> " + a.status());
        }
    }

    // ---- every handler mapping ----------------------------------------------------------------------------------

    record Route(String mapping, String pattern, String method) { }

    @Test
    void everyHandlerMappingIsCoveredByItsChainAndDeniedWithoutTheRightCredential() throws Exception {
        List<Route> routes = new ArrayList<>();
        Set<String> unknown = new TreeSet<>();
        for (var e : context.getBeansOfType(HandlerMapping.class).entrySet()) {
            HandlerMapping m = e.getValue();
            if (m instanceof AbstractHandlerMethodMapping<?> methods) {
                for (Map.Entry<?, HandlerMethod> h : methods.getHandlerMethods().entrySet()) {
                    if (!(h.getKey() instanceof RequestMappingInfo info)) {
                        unknown.add(e.getKey() + " key " + h.getKey().getClass().getName());
                        continue;
                    }
                    Set<String> verbs = new TreeSet<>();
                    info.getMethodsCondition().getMethods().forEach(v -> verbs.add(v.name()));
                    if (verbs.isEmpty()) verbs.add("GET");
                    for (String p : info.getPatternValues()) for (String v : verbs) routes.add(new Route(e.getKey(), p, v));
                }
            } else if (m instanceof AbstractUrlHandlerMapping urls) {
                for (String p : urls.getHandlerMap().keySet()) routes.add(new Route(e.getKey(), p, "GET"));
                if (urls.getRootHandler() != null) routes.add(new Route(e.getKey(), "/", "GET"));
            } else if (m instanceof RouterFunctionMapping functions) {
                if (functions.getRouterFunction() != null) unknown.add(e.getKey() + " has router functions");
            } else {
                unknown.add(e.getKey() + " " + m.getClass().getName());
            }
        }
        assertTrue(unknown.isEmpty(), "handler mappings this test can't list: " + unknown);
        assertTrue(routes.stream().anyMatch(r -> r.pattern().startsWith("/actuator/env")), "actuator not listed");
        assertTrue(routes.stream().anyMatch(r -> r.pattern().equals("/internal/debug")), "app routes not listed");

        FilterChainProxy proxy = context.getBean(FilterChainProxy.class);
        List<SecurityFilterChain> chains = proxy.getFilterChains();
        assertEquals(4, chains.size());
        String s = signIn("alice");
        String t = TestKeys.machineToken();
        List<String> table = new ArrayList<>();
        List<String> wrong = new ArrayList<>();
        for (Route r : routes) {
            String path = concrete(r.pattern());
            int expected = expectedChain(path);
            MockHttpServletRequest probe = new MockHttpServletRequest(r.method(), path);
            int actual = -1;
            for (int i = 0; i < chains.size(); i++) {
                if (chains.get(i).matches(probe)) {
                    actual = i;
                    break;
                }
            }
            int anonymous = send(r.method(), path).status();
            int withSession = send(r.method(), path, cookie(s)).status();
            int withToken = send(r.method(), path, bearer(t)).status();
            table.add(String.format("%-6s %-45s chain %d  anonymous %d  session %d  token %d  (%s)", r.method(),
                    r.pattern(), actual + 1, anonymous, withSession, withToken, r.mapping()));
            if (actual != expected) wrong.add(path + ": chain " + (actual + 1) + ", expected " + (expected + 1));
            boolean open = expected == 0;
            if (!open && !(anonymous == 401 || anonymous == 403)) wrong.add(path + ": anonymous " + anonymous);
            if (expected == 1 && !(withSession == 401 || withSession == 403))
                wrong.add(path + ": a session opened a machine route (" + withSession + ")");
            if (expected == 2 && withToken != 401) wrong.add(path + ": a token opened a browser route (" + withToken + ")");
            if (expected == 3 && !(withSession == 401 || withSession == 403) || expected == 3
                    && !(withToken == 401 || withToken == 403)) wrong.add(path + ": deny-by-default let it through");
        }
        table.sort(String::compareTo);
        System.out.println("PROOF-5 ROUTES (" + table.size() + ")\n" + String.join("\n", table));
        if (!wrong.isEmpty()) fail("routes not separated:\n" + String.join("\n", wrong));
    }

    /** The test's own statement of the split, written independently of {@link ProofApp}'s matchers. */
    private static int expectedChain(String path) {
        if (path.startsWith("/sign-in/") || path.equals("/actuator/health") || path.equals("/actuator/health/liveness")
                || path.equals("/actuator/health/readiness")) return 0;
        if (path.startsWith("/api/machine/")) return 1;
        if (path.startsWith("/api/") || path.startsWith("/app/")) return 2;
        return 3;
    }

    private static String concrete(String pattern) {
        return pattern.replaceAll("\\{\\*[^}]+}", "x/y").replaceAll("\\{[^}]+}", "x").replace("**", "x/y")
                .replace("*", "x");
    }
}
