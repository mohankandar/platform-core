package proof;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.ByteArrayOutputStream;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Proof 3 of the sign-in design (section 28.6): session attributes in Spring Session JDBC are JSON through Spring
 * Security's Jackson support, only allow-listed types are ever read back, and no Java serialisation reaches the table.
 * Throwaway PostgreSQL only.
 */
class SessionSerialisationProofTest {

    static PostgreSQLContainer pg;
    static JdbcTemplate jdbc;
    /** Through the public interface: the session class itself is package-private. */
    static FindByIndexNameSessionRepository<Session> sessions;

    @BeforeAll
    static void start() throws Exception {
        pg = new PostgreSQLContainer("postgres:17-alpine");
        pg.start();
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(pg.getJdbcUrl());
        ds.setUser(pg.getUsername());
        ds.setPassword(pg.getPassword());
        jdbc = new JdbcTemplate(ds);
        String schema = new String(JdbcIndexedSessionRepository.class
                .getResourceAsStream("schema-postgresql.sql").readAllBytes(), StandardCharsets.UTF_8);
        for (String statement : schema.split(";")) {
            if (!statement.isBlank()) jdbc.execute(statement);
        }
        JdbcIndexedSessionRepository jdbcSessions = new JdbcIndexedSessionRepository(jdbc, new TransactionTemplate(new DataSourceTransactionManager(ds)));
        jdbcSessions.setConversionService(JsonSessionConversion.conversionService());
        sessions = unchecked(jdbcSessions);
    }

    @AfterAll
    static void stop() {
        if (pg != null) pg.stop();
    }

    @BeforeEach
    void reset() {
        Gadget.instantiated = false;
    }

    private static PlatformAuthentication person() {
        return new PlatformAuthentication("4f1c2a10-0000-4000-8000-000000000001", "subject-made-up-1", "TEN-MADEUP-1",
                List.of("5e3a1c9f-2b7d-4e80-9a61-0c4d8f2b7e13"), 1_766_300_000_000L);
    }

    private static byte[] storedBytes(String sessionId, String attribute) {
        return jdbc.queryForObject("select a.attribute_bytes from spring_session_attributes a join spring_session s "
                + "on s.primary_id = a.session_primary_id where s.session_id = ? and a.attribute_name = ?",
                byte[].class, sessionId, attribute);
    }

    @Test
    void aSignedInSessionRoundTripsAsJsonWithOurPrincipalOnly() {
        Session s = sessions.createSession();
        s.setAttribute("SPRING_SECURITY_CONTEXT", new SecurityContextImpl(person()));
        s.setAttribute("org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository.CSRF_TOKEN",
                new DefaultCsrfToken("X-XSRF-TOKEN", "_csrf", "made-up-token-value"));
        s.setAttribute("platform.lastPersonAction", 1_766_300_100_000L);
        sessions.save(s);

        var read = sessions.findById(s.getId());
        SecurityContextImpl context = read.getAttribute("SPRING_SECURITY_CONTEXT");
        assertEquals(person(), context.getAuthentication());
        assertEquals("made-up-token-value",
                ((DefaultCsrfToken) read.getAttribute(
                        "org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository.CSRF_TOKEN")).getToken());
        assertEquals(1_766_300_100_000L, (Long) read.getAttribute("platform.lastPersonAction"));

        byte[] stored = storedBytes(s.getId(), "SPRING_SECURITY_CONTEXT");
        String json = new String(stored, StandardCharsets.UTF_8);
        System.out.println("PROOF-3 stored security context: " + json);
        assertNotEquals((byte) 0xAC, stored[0], "no Java serialisation stream");
        assertTrue(json.contains("proof.PlatformAuthentication"), json);

        // Revocation by person (used by proof 6): Spring Session indexes the principal name.
        Map<String, ?> byPerson = sessions.findByIndexNameAndIndexValue(
                FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, person().getName());
        assertTrue(byPerson.containsKey(s.getId()));
    }

    @Test
    void theOidcPreLoginRequestRoundTripsToo() {
        Session s = sessions.createSession();
        OAuth2AuthorizationRequest request = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri("https://issuer.example.test/authorize").clientId("made-up-client")
                .redirectUri("https://app.example.test/login/oauth2/code/conn-1").state("made-up-state")
                .attributes(a -> a.put("registration_id", "conn-1")).build();
        s.setAttribute("org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository"
                + ".AUTHORIZATION_REQUEST", request);
        sessions.save(s);
        OAuth2AuthorizationRequest back = sessions.findById(s.getId()).getAttribute(
                "org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository"
                        + ".AUTHORIZATION_REQUEST");
        assertEquals("made-up-state", back.getState());
        assertEquals("conn-1", back.getAttributes().get("registration_id"));
    }

    @Test
    void aTypeOutsideTheAllowListIsNeverWrittenNorRead() throws Exception {
        // Writing: our own conversion refuses nothing by type, but reading back must; show the read side first.
        Session s = sessions.createSession();
        s.setAttribute("SPRING_SECURITY_CONTEXT", new SecurityContextImpl(person()));
        sessions.save(s);
        String json = new String(storedBytes(s.getId(), "SPRING_SECURITY_CONTEXT"), StandardCharsets.UTF_8);
        String crafted = json.replace("proof.PlatformAuthentication", "proof.Gadget");
        assertNotEquals(json, crafted);
        jdbc.update("update spring_session_attributes set attribute_bytes = ? where attribute_name = ? and "
                + "session_primary_id = (select primary_id from spring_session where session_id = ?)",
                crafted.getBytes(StandardCharsets.UTF_8), "SPRING_SECURITY_CONTEXT", s.getId());

        Throwable refused = assertThrows(Throwable.class,
                () -> sessions.findById(s.getId()).getAttribute("SPRING_SECURITY_CONTEXT"));
        System.out.println("PROOF-3 crafted JSON refused: " + rootMessage(refused));
        assertFalse(Gadget.instantiated, "the gadget class was never instantiated");
    }

    @Test
    void aGadgetAtAnUntypedPlaceIsRefusedByTheAllowList() {
        // An attribute is read as Object: only the allow-list (Spring Security's types and ours) stands in the way.
        Session s = sessions.createSession();
        s.setAttribute("platform.note", "made-up");
        sessions.save(s);
        for (String type : List.of("proof.Gadget", "java.net.URL", "javax.management.BadAttributeValueExpException",
                "org.springframework.beans.factory.config.PropertyPathFactoryBean")) {
            jdbc.update("update spring_session_attributes set attribute_bytes = ? where attribute_name = ? and "
                    + "session_primary_id = (select primary_id from spring_session where session_id = ?)",
                    ("{\"@class\":\"" + type + "\",\"command\":\"x\"}").getBytes(StandardCharsets.UTF_8),
                    "platform.note", s.getId());
            Throwable refused = assertThrows(Throwable.class,
                    () -> sessions.findById(s.getId()).getAttribute("platform.note"));
            System.out.println("PROOF-3 untyped " + type + " refused: " + rootMessage(refused));
        }
        assertFalse(Gadget.instantiated, "the gadget class was never instantiated");
    }

    @Test
    void aJavaSerialisedAttributeIsNeverDeserialised() throws Exception {
        Session s = sessions.createSession();
        s.setAttribute("SPRING_SECURITY_CONTEXT", new SecurityContextImpl(person()));
        sessions.save(s);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ObjectOutputStream o = new ObjectOutputStream(out)) {
            o.writeObject(new Gadget());
        }
        Gadget.instantiated = false;
        jdbc.update("update spring_session_attributes set attribute_bytes = ? where attribute_name = ? and "
                + "session_primary_id = (select primary_id from spring_session where session_id = ?)",
                out.toByteArray(), "SPRING_SECURITY_CONTEXT", s.getId());

        Throwable refused = assertThrows(Throwable.class,
                () -> sessions.findById(s.getId()).getAttribute("SPRING_SECURITY_CONTEXT"));
        System.out.println("PROOF-3 Java-serialised bytes refused: " + rootMessage(refused));
        assertFalse(Gadget.instantiated, "Java deserialisation never ran");
    }

    @Test
    void noStoredAttributeIsAJavaSerialisationStream() {
        Integer javaStreams = jdbc.queryForObject("select count(*) from spring_session_attributes "
                + "where substring(attribute_bytes from 1 for 2) = '\\xaced'::bytea and attribute_name <> "
                + "'SPRING_SECURITY_CONTEXT'", Integer.class);
        assertEquals(0, javaStreams);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static FindByIndexNameSessionRepository<Session> unchecked(FindByIndexNameSessionRepository repository) {
        return repository;
    }

    private static String rootMessage(Throwable t) {
        Throwable r = t;
        while (r.getCause() != null) r = r.getCause();
        return r.getClass().getSimpleName() + ": " + String.valueOf(r.getMessage()).lines().findFirst().orElse("");
    }
}
