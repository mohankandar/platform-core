package com.documentplatform.eraselog.jdbc;

import com.documentplatform.database.schema.SchemaCheck;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static com.documentplatform.eraselog.jdbc.EraseLogSchemaException.Problem.*;

/**
 * The erase log's table in the app's database ({@code erl_position}, the applied position): its SQL file and the
 * check the app makes at startup.
 *
 * <p><b>Database rule:</b> the table is created and changed only by the app's schema step, as a separate Flyway run
 * with location {@link #LOCATION} and history table {@link #HISTORY_TABLE}. App startup never creates tables or
 * inserts rows: {@link #verify(DataSource)} only reads, and stops with a specific message if the table is missing, at
 * another version, or not usable by the app's database user, who needs only SELECT, INSERT and UPDATE.
 */
public final class EraseLogSchema {

    public static final String LOCATION = "db/platform/erase-log";
    public static final String HISTORY_TABLE = "erl_schema_history";
    public static final int VERSION = 3;
    public static final String VERSION_TABLE = "erl_schema_version";
    public static final List<String> TABLES = List.of("erl_position");
    public static final List<String> RIGHTS = List.of("SELECT", "INSERT", "UPDATE");

    private static final List<String> SCRIPTS = List.of("V1__erase_log.sql", "V2__erase_log_replay_guard.sql",
            "V3__erase_log_search_path.sql");
    private static final String RUN_STEP = "run the erase log schema step (Flyway location " + LOCATION
            + ", history table " + HISTORY_TABLE + ") before starting the app";
    private static final SchemaCheck CHECK = SchemaCheck.of("Erase log table", VERSION_TABLE, VERSION,
                    new SchemaCheck.Codes(ERL_TABLES_MISSING, ERL_VERSION_UNKNOWN, ERL_VERSION_OLDER, ERL_VERSION_NEWER,
                            ERL_TABLES_INCOMPLETE, ERL_PRIVILEGES_MISSING, ERL_CHECK_FAILED))
            .table("erl_position", RIGHTS.toArray(String[]::new))
            .runStep(RUN_STEP)
            .grants("grant SELECT, INSERT and UPDATE on erl_position (and SELECT on " + VERSION_TABLE + ") to that user");

    private EraseLogSchema() {
    }

    public static List<String> scripts() {
        return SCRIPTS;
    }

    public static String script(String name) {
        if (!SCRIPTS.contains(name)) {
            throw new IllegalArgumentException("Unknown migration file");
        }
        try (InputStream in = EraseLogSchema.class.getClassLoader().getResourceAsStream(LOCATION + "/" + name)) {
            if (in == null) {
                throw new IllegalStateException("Migration file missing from the classpath: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Checks, without changing anything, that {@code erl_position} is there at {@link #VERSION} and usable. */
    public static void verify(DataSource dataSource) {
        try {
            CHECK.verify(dataSource);
        } catch (SchemaCheck.Failed f) {
            throw new EraseLogSchemaException((EraseLogSchemaException.Problem) f.code(), f.getMessage());
        }
    }
}
