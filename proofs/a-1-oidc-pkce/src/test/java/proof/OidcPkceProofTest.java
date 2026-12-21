package proof;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Proof 1 of the sign-in design (section 28.6): OIDC Authorization Code + PKCE S256 + nonce on the server with
 * Spring Security 7.2's own oauth2Login; registrations from the database; ID-token keys through platform-outbound;
 * the signed-in session made only at the callback; a callback on another connection refused.
 * Throwaway PostgreSQL and a made-up issuer on 127.0.0.1 only.
 */
@SpringBootTest(classes = ProofApp.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OidcPkceProofTest {

    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:17-alpine");
    static final MockOidcIssuer ISSUER;

    static {
        PG.start();
        try {
            ISSUER = new MockOidcIssuer();
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", PG::getJdbcUrl);
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
    }

    @AfterAll
    static void stop() {
        ISSUER.close();
        PG.stop();
    }

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;

    HttpClient browser;

    @BeforeEach
    void setUp() {
        ISSUER.reset();
        browser = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
        jdbc.execute("create table if not exists login_connection (id text primary key, issuer text not null, "
                + "client_id text not null, client_secret_ref text not null, status text not null)");
        jdbc.update("insert into login_connection values ('conn-a', ?, ?, 'secret:made-up', 'ACTIVE') "
                + "on conflict (id) do nothing", ISSUER.issuer(), MockOidcIssuer.CLIENT_ID);
        jdbc.update("insert into login_connection values ('conn-b', ?, ?, 'secret:made-up', 'ACTIVE') "
                + "on conflict (id) do nothing", "http://127.0.0.1:9/other-issuer", MockOidcIssuer.CLIENT_ID);
    }

    String app(String path) {
        return "http://localhost:" + port + path;
    }

    HttpResponse<String> get(String url) throws Exception {
        return browser.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    String location(HttpResponse<String> r) {
        assertEquals(302, r.statusCode(), () -> "expected a redirect, got " + r.statusCode() + " " + r.body());
        String l = r.headers().firstValue("Location").orElseThrow();
        return l.startsWith("/") ? app(l) : l;
    }

    /** Starts the sign-in on a connection; answers the issuer's redirect back to the app (the callback URL). */
    String startAndGetCallback(String connection) throws Exception {
        String authorize = location(get(app("/oauth2/authorization/" + connection)));
        assertTrue(authorize.startsWith(ISSUER.issuer() + "/authorize?"), authorize);
        return location(get(authorize));
    }

    @Test
    void signInWithPkceAndNonceMakesTheSessionOnlyAtTheCallback() throws Exception {
        assertEquals(302, get(app("/private")).statusCode(), "nothing private before sign-in");
        String callback = startAndGetCallback("conn-a");

        Map<String, String> asked = ISSUER.lastAuthorize;
        System.out.println("PROOF-1 authorize request parameters: " + asked.keySet());
        assertEquals("S256", asked.get("code_challenge_method"));
        assertNotNull(asked.get("code_challenge"));
        assertNotNull(asked.get("nonce"));
        assertNotNull(asked.get("state"));
        assertEquals(app("/login/oauth2/code/conn-a"), asked.get("redirect_uri"));

        String pre = get(app("/pre")).body();
        System.out.println("PROOF-1 pre-login session: " + pre);
        String preId = pre.substring(0, pre.indexOf(':'));
        assertEquals("[org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository"
                + ".AUTHORIZATION_REQUEST]", pre.substring(pre.indexOf(':') + 1), "the pre-login session holds the OIDC request only");
        assertEquals(302, get(app("/private")).statusCode(), "the pre-login session signs nobody in");

        int jwksBefore = ProofApp.JWKS_THROUGH_OUTBOUND.get();
        int pkceBefore = ISSUER.pkceVerified.get();
        int outboundBefore = OutboundRequestFactory.CALLS.get();
        HttpResponse<String> done = get(callback);
        assertEquals(302, done.statusCode(), done.body());
        assertEquals(pkceBefore + 1, ISSUER.pkceVerified.get(), "the issuer checked the PKCE verifier");
        assertTrue(ProofApp.JWKS_THROUGH_OUTBOUND.get() > jwksBefore, "ID-token keys came through Outbound");
        assertEquals(outboundBefore + 1, OutboundRequestFactory.CALLS.get(), "the token request came through Outbound");

        HttpResponse<String> page = get(app("/private"));
        assertEquals(200, page.statusCode());
        assertEquals("signed-in:person-made-up-1:[5e3a1c9f-2b7d-4e80-9a61-0c4d8f2b7e13]", page.body());
        String after = get(app("/pre")).body();
        System.out.println("PROOF-1 signed-in session: " + after);
        assertNotEquals(preId, after.substring(0, after.indexOf(':')), "a new session ID at sign-in");
    }

    @Test
    void aConnectionAddedToTheDatabaseIsUsedWithoutRestart() throws Exception {
        jdbc.update("insert into login_connection values ('conn-new', ?, ?, 'secret:made-up', 'ACTIVE') "
                + "on conflict (id) do nothing", ISSUER.issuer(), MockOidcIssuer.CLIENT_ID);
        assertEquals(302, get(startAndGetCallback("conn-new")).statusCode());
        assertEquals(200, get(app("/private")).statusCode());
        jdbc.update("update login_connection set status = 'INACTIVE' where id = 'conn-new'");
        HttpResponse<String> gone = get(app("/oauth2/authorization/conn-new"));
        System.out.println("PROOF-1 switched-off connection: " + gone.statusCode());
        assertFalse(gone.headers().firstValue("Location").orElse("").startsWith(ISSUER.issuer()),
                "a switched-off connection no longer starts a sign-in");
    }

    @Test
    void aWrongNonceIsRefused() throws Exception {
        ISSUER.wrongNonce = true;
        HttpResponse<String> r = get(startAndGetCallback("conn-a"));
        System.out.println("PROOF-1 wrong nonce: " + r.statusCode() + " " + r.body());
        assertEquals(401, r.statusCode());
        assertEquals(302, get(app("/private")).statusCode());
    }

    @Test
    void anIdTokenSignedWithAnotherKeyIsRefused() throws Exception {
        ISSUER.signWithOtherKey = true;
        HttpResponse<String> r = get(startAndGetCallback("conn-a"));
        System.out.println("PROOF-1 other key: " + r.statusCode() + " " + r.body());
        assertEquals(401, r.statusCode());
        assertEquals(302, get(app("/private")).statusCode());
    }

    @Test
    void theCallbackOnAnotherConnectionIsRefused() throws Exception {
        String callback = startAndGetCallback("conn-a");
        int tokenCalls = ISSUER.tokenCalls.get();
        HttpResponse<String> r = get(callback.replace("/login/oauth2/code/conn-a", "/login/oauth2/code/conn-b"));
        System.out.println("PROOF-1 callback on another connection: " + r.statusCode() + " " + r.body()
               );
        assertEquals(401, r.statusCode());
        assertEquals("refused:connection_mismatch", r.body());
        assertEquals(tokenCalls, ISSUER.tokenCalls.get(), "the code was never sent anywhere");
        assertEquals(302, get(app("/private")).statusCode());
        assertEquals(401, get(callback).statusCode(), "the state was single-use: the right path is refused too now");
    }

    @Test
    void aCallbackWithAnotherIssuerIsRefused() throws Exception {
        ISSUER.issParameter = "https://issuer.example.test";
        int tokenCalls = ISSUER.tokenCalls.get();
        HttpResponse<String> r = get(startAndGetCallback("conn-a"));
        System.out.println("PROOF-1 iss of another issuer: " + r.statusCode() + " " + r.body());
        assertEquals(401, r.statusCode());
        assertEquals("refused:iss_mismatch", r.body());
        assertEquals(tokenCalls, ISSUER.tokenCalls.get(), "the code was never sent anywhere");
    }

    @Test
    void aCallbackInAnotherBrowserIsRefused() throws Exception {
        String callback = startAndGetCallback("conn-a");
        browser = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
        HttpResponse<String> r = get(callback);
        System.out.println("PROOF-1 callback in another browser: " + r.statusCode() + " " + r.body());
        assertEquals(401, r.statusCode());
        assertEquals(302, get(app("/private")).statusCode());
    }
}
