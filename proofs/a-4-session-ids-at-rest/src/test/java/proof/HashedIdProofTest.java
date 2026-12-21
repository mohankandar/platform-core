package proof;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Proof 4 of the sign-in design (section 28.6): the session table holds only a SHA-256 of the session ID, through
 * Spring Session's supported extension points, end to end through Boot's session filter and real cookies.
 */
@SpringBootTest(classes = HashedIdApp.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.session.jdbc.initialize-schema=never")
class HashedIdProofTest {

    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:17-alpine");

    static {
        PG.start();
        try (var c = DriverManager.getConnection(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
             var in = HashedIdProofTest.class.getResourceAsStream("/session-schema.sql")) {
            for (String statement : new String(in.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                if (!statement.isBlank()) c.createStatement().execute(statement);
            }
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
        PG.stop();
    }

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired FindByIndexNameSessionRepository<? extends Session> sessions;
    @Autowired org.springframework.session.jdbc.JdbcIndexedSessionRepository jdbcSessions;

    CookieManager cookies;
    HttpClient browser;

    @BeforeEach
    void newBrowser() {
        cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        browser = HttpClient.newBuilder().cookieHandler(cookies).build();
    }

    String get(String path) throws Exception {
        return browser.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString()).body();
    }

    String rawSessionId() {
        HttpCookie c = cookies.getCookieStore().getCookies().stream()
                .filter(k -> k.getName().equals("SESSION")).findFirst().orElseThrow();
        return new String(Base64.getDecoder().decode(c.getValue()), StandardCharsets.UTF_8);
    }

    static String sha256(String s) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }

    List<String> storedIds() {
        return jdbc.queryForList("select session_id from spring_session", String.class);
    }

    @Test
    void theTableHoldsOnlyTheHashAndTheSessionStillWorks() throws Exception {
        assertEquals("1", get("/count"));
        String raw = rawSessionId();
        assertEquals("2", get("/count"), "the session is found again by its hashed ID");
        assertEquals("3", get("/count"));
        assertEquals(raw, rawSessionId(), "the cookie was never rewritten (to the hash or otherwise)");

        String stored = jdbc.queryForObject("select session_id from spring_session where session_id = ?",
                String.class, sha256(raw));
        System.out.println("PROOF-4 cookie session ID: " + raw.length() + " chars; stored: " + stored);
        assertEquals(sha256(raw), stored);
        assertFalse(storedIds().contains(raw), "the raw session ID is nowhere in the table");
        Integer rawAnywhere = jdbc.queryForObject("select count(*) from spring_session s "
                + "left join spring_session_attributes a on a.session_primary_id = s.primary_id "
                + "where s.session_id = ? or s.primary_id = ? or position(convert_to(?, 'UTF8') in "
                + "coalesce(a.attribute_bytes, ''::bytea)) > 0", Integer.class, raw, raw, raw);
        assertEquals(0, rawAnywhere, "nor in any attribute");
    }

    @Test
    void theStoredHashUsedAsACookieOpensNothing() throws Exception {
        assertEquals("1", get("/count"));
        assertEquals("2", get("/count"));
        String hash = sha256(rawSessionId());

        newBrowser();
        HttpCookie stolen = new HttpCookie("SESSION",
                Base64.getEncoder().encodeToString(hash.getBytes(StandardCharsets.UTF_8)));
        stolen.setPath("/");
        stolen.setVersion(0);
        cookies.getCookieStore().add(URI.create("http://localhost:" + port), stolen);
        String answer = get("/count");
        System.out.println("PROOF-4 a cookie made from the stored value: count=" + answer);
        assertEquals("1", answer, "a fresh session: the stored value is not a usable session ID");
    }

    @Test
    void signInChangesTheIdAndTheOldOneStopsWorking() throws Exception {
        get("/count");
        String before = rawSessionId();
        assertEquals("signed-in", get("/sign-in?person=conn-1%7Cperson-made-up-1"));
        String after = rawSessionId();
        assertNotEquals(before, after);
        assertEquals("conn-1|person-made-up-1", get("/who"));
        assertTrue(storedIds().contains(sha256(after)));
        assertFalse(storedIds().contains(sha256(before)), "the old ID's hash is gone");
        assertFalse(storedIds().contains(after));

        newBrowser();
        HttpCookie old = new HttpCookie("SESSION",
                Base64.getEncoder().encodeToString(before.getBytes(StandardCharsets.UTF_8)));
        old.setPath("/");
        old.setVersion(0);
        cookies.getCookieStore().add(URI.create("http://localhost:" + port), old);
        assertEquals("nobody", get("/who"), "the pre-sign-in ID opens nothing");
    }

    @Test
    void revocationByPersonStillWorks() throws Exception {
        get("/sign-in?person=conn-1%7Cperson-made-up-2");
        String raw = rawSessionId();
        assertEquals("conn-1|person-made-up-2", get("/who"));

        Map<String, ? extends Session> found = sessions.findByIndexNameAndIndexValue(
                FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, "conn-1|person-made-up-2");
        System.out.println("PROOF-4 sessions found by person, keyed by: " + found.keySet());
        assertEquals(List.of(sha256(raw)), List.copyOf(found.keySet()), "keyed by the stored hash, never the raw ID");

        // Saving a session from that list must not hash it twice (it stays findable by its cookie).
        @SuppressWarnings("unchecked")
        FindByIndexNameSessionRepository<Session> repo = (FindByIndexNameSessionRepository<Session>) sessions;
        Session listed = found.values().iterator().next();
        listed.setAttribute("platform.mark", "x");
        repo.save(listed);
        assertEquals("conn-1|person-made-up-2", get("/who"), "still the same session after a save from the list");

        found.keySet().forEach(repo::deleteById);
        assertEquals("nobody", get("/who"), "revoked: the next request has no session");
        assertFalse(storedIds().contains(sha256(raw)));
    }

    @Test
    void thePurgeByExpiryIsUnchanged() throws Exception {
        get("/count");
        String hash = sha256(rawSessionId());
        jdbc.update("update spring_session set expiry_time = 0 where session_id = ?", hash);
        jdbcSessions.cleanUpExpiredSessions(); // Spring's own purge, Spring's own query
        assertFalse(storedIds().contains(hash));
        assertEquals("1", get("/count"));
    }
}
