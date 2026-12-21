package com.documentplatform.proof.session;

import com.documentplatform.jobs.Job;
import com.documentplatform.jobs.JobContext;
import com.documentplatform.jobs.JobRunner;
import com.documentplatform.jobs.WorkGate;
import com.documentplatform.jobs.jdbc.JobSchema;
import com.documentplatform.jobs.jdbc.PostgresJobLeases;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.session.SessionRepository;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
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
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proof 2 of the sign-in design (section 28.6): Spring Session JDBC as Spring Boot 4.2 configures it, on PostgreSQL.
 * <ul>
 *   <li>the tables are made by the schema step as the schema owner; the app runs with
 *       {@code spring.session.jdbc.initialize-schema=never} as a login with only SELECT, INSERT, UPDATE and DELETE;</li>
 *   <li>two app instances share one session with no sticky routing: alternate requests, sign-out on one seen by the other;</li>
 *   <li>Spring Session's own purge (a timer on every instance) is switched off, and the purge runs as a platform-jobs
 *       one-instance job: never on two instances at the same time.</li>
 * </ul>
 * Kill criteria checked: no DDL right at run time, no other data store, no sticky routing.
 */
class SessionJdbcProofTest {

    private static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");
    private static final String SCHEMA = "app";
    private static final String RUNTIME = "app_runtime";
    private static final String RUNTIME_PW = "runtime-pw-test-only";
    private static final List<String> SESSION_TABLES = List.of("spring_session", "spring_session_attributes");
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private static ConfigurableApplicationContext a;
    private static ConfigurableApplicationContext b;

    @BeforeAll
    static void installation() throws Exception {
        PG.start();
        // The schema step, as the schema owner: Spring Session's own PostgreSQL script and the jobs' lease table.
        exec(owner(null), "create schema " + SCHEMA);
        exec(owner(SCHEMA), resource("org/springframework/session/jdbc/schema-postgresql.sql"));
        for (String script : JobSchema.scripts()) exec(owner(SCHEMA), JobSchema.script(script));
        // The runtime login: DML only, no CREATE anywhere.
        exec(owner(null), "create role " + RUNTIME + " login password '" + RUNTIME_PW + "'",
                "revoke create on schema public from public",
                "grant usage on schema " + SCHEMA + " to " + RUNTIME,
                "grant select, insert, update, delete on " + SCHEMA + ".spring_session, " + SCHEMA
                        + ".spring_session_attributes to " + RUNTIME,
                "grant select, insert, update on " + SCHEMA + ".job_lease to " + RUNTIME,
                "grant select on " + SCHEMA + "." + JobSchema.VERSION_TABLE + " to " + RUNTIME);
        a = start("a", SCHEMA, "never");
        b = start("b", SCHEMA, "never");
    }

    @AfterAll
    static void close() {
        if (a != null) a.close();
        if (b != null) b.close();
        PG.stop();
    }

    @BeforeEach
    void noSessionsAndNoLease() throws SQLException {
        exec(owner(SCHEMA), "delete from spring_session", "delete from job_lease");
    }

    @Test
    void theRuntimeLoginHasNoDdlRightAndTheSessionsAreInTheAppsOwnDatabase() throws SQLException {
        assertFalse(bool("select has_schema_privilege('" + RUNTIME + "', '" + SCHEMA + "', 'CREATE')"));
        assertFalse(bool("select has_schema_privilege('" + RUNTIME + "', 'public', 'CREATE')"));
        assertFalse(bool("select has_database_privilege('" + RUNTIME + "', current_database(), 'CREATE')"));
        for (String t : SESSION_TABLES) {
            assertEquals("DELETE,INSERT,SELECT,UPDATE", text("select string_agg(privilege_type, ',' order by privilege_type)"
                    + " from information_schema.role_table_grants where grantee = '" + RUNTIME + "' and table_name = '" + t + "'"));
            assertFalse(bool("select exists (select 1 from pg_tables where schemaname = '" + SCHEMA + "' and tablename = '"
                    + t + "' and tableowner = '" + RUNTIME + "')"));
        }
        // One session store, the JDBC one, on the app's DataSource: no other data store.
        Map<String, SessionRepository> stores = a.getBeansOfType(SessionRepository.class);
        assertEquals(1, stores.size());
        assertInstanceOf(JdbcIndexedSessionRepository.class, stores.values().iterator().next());
    }

    @Test
    void twoInstancesShareOneSessionWithoutStickyRouting() throws Exception {
        String cookie = null;
        int expected = 0;
        for (ConfigurableApplicationContext on : List.of(a, b, a, b, b, a)) {
            HttpResponse<String> r = call(on, "POST", "/count", cookie);
            if (cookie == null) cookie = sessionCookie(r);
            assertEquals(String.valueOf(++expected), r.body(), "count on " + on.getId());
        }
        assertEquals("6", call(b, "GET", "/count", cookie).body());
        assertEquals(1L, number("select count(*) from " + SCHEMA + ".spring_session"));

        // Signed out on one instance: the next request on the other has no session.
        assertEquals(200, call(a, "POST", "/sign-out", cookie).statusCode());
        assertEquals("none", call(b, "GET", "/count", cookie).body());
        assertEquals(0L, number("select count(*) from " + SCHEMA + ".spring_session"));
    }

    @Test
    void withoutTheSchemaStepTheAppCannotMakeTheTablesItself() throws Exception {
        exec(owner(null), "create schema bare", "grant usage on schema bare to " + RUNTIME);
        String tables = "select count(*) from pg_tables where schemaname = 'bare'";

        // Finding: Boot 4.2 sets spring.session.jdbc.continue-on-error=true by default. Asked to create the tables as
        // the DML-only login, Boot is refused (42501, logged at DEBUG only) and the app starts anyway, without tables:
        // the first request that needs a session fails. So R1 needs "never" and a start-up check of the tables.
        try (ConfigurableApplicationContext c = start("c", "bare", "always")) {
            assertEquals(0L, number(tables), "the runtime login made a table");
            assertEquals(500, call(c, "POST", "/count", null).statusCode(), "a session without its table");
        }

        // With continue-on-error=false, the start itself is refused: permission denied, no CREATE right.
        Exception e = assertThrows(Exception.class,
                () -> start("d", "bare", "always", "spring.session.jdbc.continue-on-error=false").close());
        assertTrue(chain(e).contains("42501"), "permission denied (42501) expected, got: " + chain(e));
        assertEquals(0L, number(tables));
    }

    @Test
    void thePurgeRunsOnOneInstanceAtATime() throws Exception {
        String kept = sessionCookie(call(a, "POST", "/count", null));
        for (int i = 0; i < 3; i++) call(b, "POST", "/short-lived", null);
        Thread.sleep(1500);
        long expiredBefore = number("select count(*) from " + SCHEMA + ".spring_session where expiry_time < "
                + "(extract(epoch from clock_timestamp()) * 1000)::bigint");
        assertTrue(expiredBefore >= 3, "expired rows before the purge: " + expiredBefore);

        List<long[]> runs = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger overlaps = new AtomicInteger();
        List<JobRunner> runners = new ArrayList<>();
        int n = 0;
        for (ConfigurableApplicationContext on : List.of(a, b)) {
            int instance = ++n;
            JdbcIndexedSessionRepository sessions = on.getBean(JdbcIndexedSessionRepository.class);
            Job purge = new Job() {
                public String name() { return "session.purge"; }
                public Duration every() { return Duration.ofSeconds(1); }
                public Scope scope() { return Scope.ONE_INSTANCE; }
                public void run(JobContext context) throws InterruptedException {
                    if (inside.incrementAndGet() > 1) overlaps.incrementAndGet();
                    long from = System.nanoTime();
                    try {
                        sessions.cleanUpExpiredSessions();
                        Thread.sleep(400); // widen the window two instances could overlap in
                    } finally {
                        inside.decrementAndGet();
                        runs.add(new long[] {instance, from, System.nanoTime()});
                    }
                }
            };
            JobRunner runner = new JobRunner(List.of(purge), new PostgresJobLeases(on.getBean(DataSource.class)),
                    WorkGate.of(List.of(), List.of(), Duration.ZERO, Clock.systemUTC()),
                    new JobRunner.Settings("instance-" + instance, Duration.ofSeconds(30), Duration.ofSeconds(5)),
                    Clock.systemUTC());
            runners.add(runner);
        }
        runners.forEach(JobRunner::start);
        Thread.sleep(8000);
        runners.forEach(JobRunner::stop);

        assertTrue(runs.size() >= 3, "purge runs: " + runs.size());
        assertEquals(0, overlaps.get(), "two instances purged at the same time");
        List<long[]> sorted = new ArrayList<>(runs);
        sorted.sort((x, y) -> Long.compare(x[1], y[1]));
        for (int i = 1; i < sorted.size(); i++) {
            assertTrue(sorted.get(i)[1] >= sorted.get(i - 1)[2], "run " + i + " started before the run before it ended");
        }
        assertEquals(0L, number("select count(*) from " + SCHEMA + ".spring_session where expiry_time < "
                + "(extract(epoch from clock_timestamp()) * 1000)::bigint"));
        assertEquals(1L, number("select count(*) from " + SCHEMA + ".spring_session"));
        assertEquals("1", call(b, "GET", "/count", kept).body(), "the live session survives the purge");
        System.out.println("PROOF2 purge runs=" + runs.size() + " by instance 1: "
                + runs.stream().filter(r -> r[0] == 1).count() + ", by instance 2: "
                + runs.stream().filter(r -> r[0] == 2).count() + ", overlaps=" + overlaps.get());
    }

    // ---------- the app ----------

    @SpringBootApplication
    @RestController
    static class ProofApp {

        @PostMapping("/count")
        String count(HttpServletRequest request) {
            HttpSession s = request.getSession(true);
            Integer n = (Integer) s.getAttribute("n");
            int next = n == null ? 1 : n + 1;
            s.setAttribute("n", next);
            return String.valueOf(next);
        }

        @GetMapping("/count")
        String read(HttpServletRequest request) {
            HttpSession s = request.getSession(false);
            return s == null ? "none" : String.valueOf(s.getAttribute("n"));
        }

        @PostMapping("/short-lived")
        String shortLived(HttpServletRequest request) {
            HttpSession s = request.getSession(true);
            s.setMaxInactiveInterval(1);
            s.setAttribute("n", 0);
            return "ok";
        }

        @PostMapping("/sign-out")
        String signOut(HttpServletRequest request) {
            HttpSession s = request.getSession(false);
            if (s != null) s.invalidate();
            return "ok";
        }
    }

    private static ConfigurableApplicationContext start(String id, String schema, String initialize, String... extra) {
        return new SpringApplicationBuilder(ProofApp.class).properties(extra).properties(
                "spring.application.name=proof-" + id,
                "spring.main.banner-mode=off",
                "server.port=0",
                "server.address=127.0.0.1",
                "spring.datasource.url=" + PG.getJdbcUrl() + (PG.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=" + schema,
                "spring.datasource.username=" + RUNTIME,
                "spring.datasource.password=" + RUNTIME_PW,
                "spring.session.jdbc.initialize-schema=" + initialize,
                // Spring Session's purge timer runs on every instance; off, the platform job takes its place.
                "spring.session.jdbc.cleanup-cron=-",
                "logging.level.root=WARN").run();
    }

    private static HttpResponse<String> call(ConfigurableApplicationContext on, String method, String path, String cookie)
            throws IOException, InterruptedException {
        int port = ((WebServerApplicationContext) on).getWebServer().getPort();
        HttpRequest.Builder r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (cookie != null) r.header("Cookie", cookie);
        return HTTP.send(r.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String sessionCookie(HttpResponse<?> r) {
        return r.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("SESSION="))
                .map(c -> c.substring(0, c.indexOf(';') < 0 ? c.length() : c.indexOf(';'))).findFirst()
                .orElseThrow(() -> new AssertionError("no SESSION cookie"));
    }

    private static String chain(Throwable e) {
        StringBuilder s = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) {
            s.append(t.getClass().getSimpleName()).append(": ").append(t.getMessage()).append(" | ");
            if (t instanceof SQLException q) s.append("state ").append(q.getSQLState()).append(" | ");
        }
        return s.toString();
    }

    private static String resource(String name) throws IOException {
        try (InputStream in = SessionJdbcProofTest.class.getClassLoader().getResourceAsStream(name)) {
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

    private static String text(String sql) throws SQLException {
        try (Connection c = owner(null).getConnection(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) {
            r.next();
            return r.getString(1);
        }
    }

    private static boolean bool(String sql) throws SQLException {
        return Boolean.parseBoolean(text(sql)) || "t".equals(text(sql));
    }

    private static long number(String sql) throws SQLException {
        return Long.parseLong(text(sql));
    }
}
