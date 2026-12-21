package proof;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.config.SessionRepositoryCustomizer;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Proof 4: the session table keeps only a SHA-256 of the session ID. Done entirely with Spring Session's supported
 * extension points: Boot's {@link SessionRepositoryCustomizer} and the repository's query setters. No fork, no copy.
 *
 * <ul>
 *   <li>written: the ID is hashed in SQL on insert and on ID change;</li>
 *   <li>read: the lookup hashes the presented ID and hands the presented ID back as {@code SESSION_ID}, so the
 *       session keeps the caller's own ID and the cookie is never rewritten to the hash;</li>
 *   <li>by person: the list query returns stored hashes (the raw ID is not recoverable, by design); a session from
 *       that list can be deleted, and saved without being hashed twice.</li>
 * </ul>
 */
@SpringBootApplication
public class HashedIdApp {

    /** The SHA-256 of a session ID as lowercase hex, in PostgreSQL. */
    static String hashOf(String sqlValue) {
        return "encode(sha256(convert_to(" + sqlValue + ", 'UTF8')), 'hex')";
    }

    /** One parameter, used twice: the presented ID. */
    private static final String PRESENTED = "WITH P(ID) AS (SELECT CAST(? AS VARCHAR(64)))\n";

    /** A stored hash (64 lowercase hex) passes through; a session ID from the cookie (a UUID) is hashed. */
    private static final String AS_STORED = "CASE WHEN P.ID ~ '^[0-9a-f]{64}$' THEN P.ID ELSE " + hashOf("P.ID") + " END";

    @Bean
    SessionRepositoryCustomizer<JdbcIndexedSessionRepository> hashedSessionIds() {
        return repository -> {
            repository.setCreateSessionQuery("""
                    INSERT INTO %TABLE_NAME% (PRIMARY_ID, SESSION_ID, CREATION_TIME, LAST_ACCESS_TIME,
                        MAX_INACTIVE_INTERVAL, EXPIRY_TIME, PRINCIPAL_NAME)
                    VALUES (?, """ + hashOf("?") + ", ?, ?, ?, ?, ?)");
            repository.setGetSessionQuery(PRESENTED + """
                    SELECT S.PRIMARY_ID, P.ID AS SESSION_ID, S.CREATION_TIME, S.LAST_ACCESS_TIME,
                        S.MAX_INACTIVE_INTERVAL, SA.ATTRIBUTE_NAME, SA.ATTRIBUTE_BYTES
                    FROM P
                    JOIN %TABLE_NAME% S ON S.SESSION_ID = """ + hashOf("P.ID") + """

                    LEFT JOIN %TABLE_NAME%_ATTRIBUTES SA ON S.PRIMARY_ID = SA.SESSION_PRIMARY_ID""");
            repository.setUpdateSessionQuery(PRESENTED + """
                    UPDATE %TABLE_NAME%
                    SET SESSION_ID = """ + AS_STORED + """
                    , LAST_ACCESS_TIME = ?, MAX_INACTIVE_INTERVAL = ?, EXPIRY_TIME = ?, PRINCIPAL_NAME = ?
                    FROM P
                    WHERE PRIMARY_ID = ?""");
            repository.setDeleteSessionQuery(PRESENTED + """
                    DELETE FROM %TABLE_NAME% USING P
                    WHERE SESSION_ID = """ + AS_STORED + """

                    AND MAX_INACTIVE_INTERVAL >= 0""");
            // The list by person and the purge by expiry keep Spring's own queries.
        };
    }

    @RestController
    static class Pages {
        @GetMapping("/count")
        String count(HttpSession session) {
            Integer n = (Integer) session.getAttribute("n");
            n = n == null ? 1 : n + 1;
            session.setAttribute("n", n);
            return String.valueOf(n);
        }

        @GetMapping("/sign-in")
        String signIn(HttpServletRequest request, @RequestParam("person") String person) {
            request.getSession();
            request.changeSessionId(); // as at sign-in: a new ID
            request.getSession().setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, person);
            return "signed-in";
        }

        @GetMapping("/who")
        String who(HttpServletRequest request) {
            HttpSession s = request.getSession(false);
            Object p = s == null ? null : s.getAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME);
            return p == null ? "nobody" : p.toString();
        }
    }
}
