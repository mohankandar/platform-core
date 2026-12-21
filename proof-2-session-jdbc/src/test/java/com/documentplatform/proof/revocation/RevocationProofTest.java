package com.documentplatform.proof.revocation;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.OncePerRequestFilter;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proof 6 of the sign-in design (section 28.6): revocation across instances, on proof 2's set-up (Spring Session JDBC,
 * tables from the schema step, a DML-only login, two instances, no sticky routing).
 * <ul>
 *   <li>revoke by person: IT's action on one instance deletes every session of that person through Spring Session's
 *       principal index ({@link FindByIndexNameSessionRepository}); the next request on the other instance is refused at
 *       once, because the JDBC repository reads the session from the database on every request;</li>
 *   <li>the per-request validity check: each request compares the session's creation time with the person's
 *       "revoked at" time, cached per person for at most the cache time; a session that escaped the deletion (made by a
 *       sign-in racing the revocation) is refused on any instance within that time.</li>
 * </ul>
 * Kill criteria checked: no sticky routing, no message bus, no custom repository (Spring's own, as Boot makes it).
 */
class RevocationProofTest {

    private static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");
    private static final String SCHEMA = "app";
    private static final String RUNTIME = "app_runtime";
    private static final String RUNTIME_PW = "runtime-pw-test-only";
    private static final Duration CACHE = Duration.ofSeconds(3);
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private static ConfigurableApplicationContext a;
    private static ConfigurableApplicationContext b;

    @BeforeAll
    static void installation() throws Exception {
        PG.start();
        // The schema step: Spring Session's tables and the app's revocation table, as the schema owner.
        exec(owner(null), "create schema " + SCHEMA);
        exec(owner(SCHEMA), resource("org/springframework/session/jdbc/schema-postgresql.sql"),
                "create table person_revocation (principal varchar(100) primary key, revoked_at bigint not null)");
        exec(owner(null), "create role " + RUNTIME + " login password '" + RUNTIME_PW + "'",
                "revoke create on schema public from public",
                "grant usage on schema " + SCHEMA + " to " + RUNTIME,
                "grant select, insert, update, delete on " + SCHEMA + ".spring_session, " + SCHEMA
                        + ".spring_session_attributes to " + RUNTIME,
                "grant select, insert, update on " + SCHEMA + ".person_revocation to " + RUNTIME);
        a = start("a");
        b = start("b");
    }

    @AfterAll
    static void close() {
        if (a != null) a.close();
        if (b != null) b.close();
        PG.stop();
    }

    @BeforeEach
    void clean() throws SQLException {
        exec(owner(SCHEMA), "delete from spring_session", "delete from person_revocation");
        a.getBean(RevocationCheck.class).forget();
        b.getBean(RevocationCheck.class).forget();
    }

    @Test
    void revokingAPersonOnOneInstanceRefusesTheirNextRequestOnTheOtherAtOnce() throws Exception {
        String xOnA = signIn(a, "person-x");
        String xOnB = signIn(b, "person-x");
        String yOnB = signIn(b, "person-y");
        // Both instances have served and cached "not revoked" for person-x.
        for (ConfigurableApplicationContext on : List.of(a, b)) {
            assertEquals("person-x", me(on, xOnA).body());
            assertEquals("person-x", me(on, xOnB).body());
        }

        HttpResponse<String> revoked = call(a, "POST", "/it/revoke?person=person-x", null);
        assertEquals("2", revoked.body(), "sessions deleted through the principal index");
        long at = System.nanoTime();

        // The very next request, on either instance, with either of person-x's cookies: refused, inside the cache time.
        assertEquals(401, me(b, xOnA).statusCode());
        assertEquals(401, me(b, xOnB).statusCode());
        assertEquals(401, me(a, xOnB).statusCode());
        long took = Duration.ofNanos(System.nanoTime() - at).toMillis();
        assertTrue(took < CACHE.toMillis(), "refused after " + took + " ms");
        // Another person is untouched.
        assertEquals("person-y", me(a, yOnB).body());
        assertEquals(1L, number("select count(*) from " + SCHEMA + ".spring_session"));
        System.out.println("PROOF6 revoke by person: next requests refused within " + took + " ms");
    }

    @Test
    void aSessionThatEscapedTheDeletionIsRefusedOnEveryInstanceWithinTheCacheTime() throws Exception {
        String xOnB = signIn(b, "person-x");
        assertEquals("person-x", me(b, xOnB).body()); // B has cached "not revoked" for person-x
        assertEquals("person-x", me(a, xOnB).body()); // and A too

        // The race: the revocation time is recorded, but this session was made by a sign-in after the list was read,
        // so the deletion did not reach it. Only the validity check can end it.
        exec(owner(SCHEMA), "insert into person_revocation values ('person-x', "
                + "(extract(epoch from clock_timestamp()) * 1000)::bigint)");
        long at = System.nanoTime();
        int status;
        do {
            status = me(b, xOnB).statusCode();
            if (status == 200) Thread.sleep(100);
        } while (status == 200 && Duration.ofNanos(System.nanoTime() - at).compareTo(CACHE.plusSeconds(5)) < 0);
        long took = Duration.ofNanos(System.nanoTime() - at).toMillis();
        assertEquals(401, status, "still served after " + took + " ms");
        assertTrue(took <= CACHE.toMillis() + 500, "refused only after " + took + " ms, cache " + CACHE.toMillis());
        // Refused on the other instance too (its own cache), and the session is gone for everyone.
        assertEquals(401, me(a, xOnB).statusCode());
        assertEquals(0L, number("select count(*) from " + SCHEMA + ".spring_session"));

        // A sign-in after the revocation is a new session and works. (One second apart: the revocation time is the
        // database's clock and the session's creation time the app's; see the report on clocks.)
        Thread.sleep(1000);
        String again = signIn(a, "person-x");
        assertEquals("person-x", me(b, again).body());
        System.out.println("PROOF6 validity check: an escaped session refused after " + took + " ms (cache "
                + CACHE.toMillis() + " ms)");
    }

    @Test
    void theRepositoryIsSpringsOwnAndNothingElseCarriesTheRevocation() {
        Map<String, SessionRepository> stores = a.getBeansOfType(SessionRepository.class);
        assertEquals(1, stores.size());
        assertInstanceOf(JdbcIndexedSessionRepository.class, stores.values().iterator().next());
        assertEquals(JdbcIndexedSessionRepository.class, stores.values().iterator().next().getClass());
    }

    // ---------- the app ----------

    @SpringBootApplication
    @RestController
    static class RevocationApp {

        private final FindByIndexNameSessionRepository<? extends Session> sessions;
        private final JdbcTemplate jdbc;

        RevocationApp(FindByIndexNameSessionRepository<? extends Session> sessions, JdbcTemplate jdbc) {
            this.sessions = sessions;
            this.jdbc = jdbc;
        }

        /** Stands for the end of a sign-in: Spring Security sets the same index name from its context. */
        @PostMapping("/sign-in")
        String signIn(@RequestParam("person") String person, HttpServletRequest request) {
            HttpSession old = request.getSession(false);
            if (old != null) old.invalidate();
            HttpSession s = request.getSession(true);
            s.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, person);
            return "ok";
        }

        @GetMapping("/me")
        String me(HttpServletRequest request, HttpServletResponse response) {
            HttpSession s = request.getSession(false);
            Object who = s == null ? null : s.getAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME);
            if (who == null) {
                response.setStatus(401);
                return "";
            }
            return who.toString();
        }

        /** IT's "sign this person out everywhere": record the time, then delete every session through the index. */
        @PostMapping("/it/revoke")
        String revoke(@RequestParam("person") String person) {
            jdbc.update("insert into person_revocation values (?, (extract(epoch from clock_timestamp()) * 1000)::bigint)"
                    + " on conflict (principal) do update set revoked_at = excluded.revoked_at", person);
            var found = sessions.findByPrincipalName(person);
            found.keySet().forEach(sessions::deleteById);
            return String.valueOf(found.size());
        }
    }

    /** The per-request validity check, after Spring Session's filter: a session made before the person's revocation ends. */
    @Component
    static class RevocationCheck extends OncePerRequestFilter {

        private final JdbcTemplate jdbc;
        private final Duration cacheFor;
        private final Map<String, long[]> cache = new ConcurrentHashMap<>(); // person -> {revokedAt, readAt}

        RevocationCheck(JdbcTemplate jdbc, @Value("${proof.revocation.cache-for}") Duration cacheFor) {
            this.jdbc = jdbc;
            this.cacheFor = cacheFor;
        }

        void forget() {
            cache.clear();
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            HttpSession s = request.getSession(false);
            Object who = s == null ? null : s.getAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME);
            if (who != null && s.getCreationTime() <= revokedAt(who.toString())) {
                s.invalidate();
                response.setStatus(401);
                return;
            }
            chain.doFilter(request, response);
        }

        private long revokedAt(String person) {
            long now = System.nanoTime();
            long[] held = cache.get(person);
            if (held != null && now - held[1] < cacheFor.toNanos()) return held[0];
            List<Long> found = jdbc.queryForList("select revoked_at from person_revocation where principal = ?", Long.class,
                    person);
            long at = found.isEmpty() ? Long.MIN_VALUE : found.get(0);
            cache.put(person, new long[] {at, now});
            return at;
        }
    }

    private static ConfigurableApplicationContext start(String id) {
        return new SpringApplicationBuilder(RevocationApp.class).properties(
                "spring.application.name=revocation-" + id,
                "spring.main.banner-mode=off",
                "server.port=0",
                "server.address=127.0.0.1",
                "spring.datasource.url=" + PG.getJdbcUrl() + (PG.getJdbcUrl().contains("?") ? "&" : "?")
                        + "currentSchema=" + SCHEMA,
                "spring.datasource.username=" + RUNTIME,
                "spring.datasource.password=" + RUNTIME_PW,
                "spring.session.jdbc.initialize-schema=never",
                "spring.session.jdbc.cleanup-cron=-",
                "proof.revocation.cache-for=" + CACHE.toMillis() + "ms",
                "logging.level.root=WARN").run();
    }

    private static String signIn(ConfigurableApplicationContext on, String person) throws Exception {
        HttpResponse<String> r = call(on, "POST", "/sign-in?person=" + person, null);
        assertEquals(200, r.statusCode());
        return r.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("SESSION="))
                .map(c -> c.substring(0, c.indexOf(';') < 0 ? c.length() : c.indexOf(';'))).findFirst()
                .orElseThrow(() -> new AssertionError("no SESSION cookie"));
    }

    private static HttpResponse<String> me(ConfigurableApplicationContext on, String cookie) throws Exception {
        return call(on, "GET", "/me", cookie);
    }

    private static HttpResponse<String> call(ConfigurableApplicationContext on, String method, String path, String cookie)
            throws IOException, InterruptedException {
        int port = ((WebServerApplicationContext) on).getWebServer().getPort();
        HttpRequest.Builder r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (cookie != null) r.header("Cookie", cookie);
        return HTTP.send(r.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String resource(String name) throws IOException {
        try (InputStream in = RevocationProofTest.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) throw new IllegalStateException("missing " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static PGSimpleDataSource owner(String schema) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        if (schema != null) ds.setCurrentSchema(schema);
        return ds;
    }

    private static void exec(DataSource ds, String... sql) throws SQLException {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            for (String q : sql) s.execute(q);
        }
    }

    private static long number(String sql) throws SQLException {
        try (Connection c = owner(null).getConnection(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) {
            r.next();
            return r.getLong(1);
        }
    }
}
