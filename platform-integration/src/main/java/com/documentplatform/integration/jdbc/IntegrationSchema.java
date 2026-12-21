package com.documentplatform.integration.jdbc;

import com.documentplatform.database.schema.SchemaCheck;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.documentplatform.integration.jdbc.IntegrationSchemaException.Problem.*;

/**
 * The integration tables in the app's database ({@code int_integration}, {@code int_integration_version}, and since
 * version 2 {@code int_credential}, {@code int_credential_change}, {@code int_callback_outbox}): their SQL
 * file and the check the app makes at startup.
 *
 * <p><b>Database rule:</b> the tables are created and changed only by the app's schema step, as a separate Flyway run
 * with location {@link #LOCATION} and history table {@link #HISTORY_TABLE}. App startup never creates tables:
 * {@link #verify(DataSource)} only reads, and stops with a specific message if a table is missing, at another version,
 * or not usable by the app's database user, who needs only DML rights ({@link #RIGHTS}).
 */
public final class IntegrationSchema {

    public static final String LOCATION = "db/platform/integration";
    public static final String HISTORY_TABLE = "int_schema_history";
    public static final int VERSION = 3;
    public static final String VERSION_TABLE = "int_schema_version";
    /** Table → the rights the app's database user needs on it. */
    public static final Map<String, List<String>> RIGHTS;

    static {
        Map<String, List<String>> r = new LinkedHashMap<>();
        r.put("int_integration", List.of("SELECT", "INSERT", "UPDATE"));
        r.put("int_integration_version", List.of("SELECT", "INSERT"));
        r.put("int_credential", List.of("SELECT", "INSERT", "UPDATE"));
        r.put("int_credential_change", List.of("SELECT", "INSERT"));
        r.put("int_callback_outbox", List.of("SELECT", "INSERT", "UPDATE", "DELETE"));
        RIGHTS = java.util.Collections.unmodifiableMap(r);
    }

    private static final List<String> SCRIPTS = List.of("V1__integration.sql", "V2__credentials_callbacks.sql",
            "V3__integration_search_path.sql");
    private static final String RUN_STEP = "run the integration schema step (Flyway location " + LOCATION
            + ", history table " + HISTORY_TABLE + ") before starting the app";
    private static final SchemaCheck CHECK;

    static {
        SchemaCheck check = SchemaCheck.of("Integration tables", VERSION_TABLE, VERSION, new SchemaCheck.Codes(
                INT_TABLES_MISSING, INT_VERSION_UNKNOWN, INT_VERSION_OLDER, INT_VERSION_NEWER, INT_TABLES_INCOMPLETE,
                INT_PRIVILEGES_MISSING, INT_CHECK_FAILED));
        for (Map.Entry<String, List<String>> e : RIGHTS.entrySet()) {
            check = check.table(e.getKey(), e.getValue().toArray(String[]::new));
        }
        CHECK = check.runStep(RUN_STEP).grants("grant SELECT, INSERT, UPDATE on int_integration and int_credential, "
                + "SELECT, INSERT on int_integration_version and int_credential_change, SELECT, INSERT, UPDATE, DELETE "
                + "on int_callback_outbox and SELECT on " + VERSION_TABLE + " to that user");
    }

    private IntegrationSchema() {
    }

    public static List<String> scripts() {
        return SCRIPTS;
    }

    public static String script(String name) {
        if (!SCRIPTS.contains(name)) throw new IllegalArgumentException("Unknown migration file");
        try (InputStream in = IntegrationSchema.class.getClassLoader().getResourceAsStream(LOCATION + "/" + name)) {
            if (in == null) throw new IllegalStateException("Migration file missing from the classpath: " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Checks, without changing anything, that the tables are there at {@link #VERSION} and usable. */
    public static void verify(DataSource dataSource) {
        try {
            CHECK.verify(dataSource);
        } catch (SchemaCheck.Failed f) {
            throw new IntegrationSchemaException((IntegrationSchemaException.Problem) f.code(), f.getMessage());
        }
    }
}
