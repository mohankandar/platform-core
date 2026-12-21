package com.documentplatform.licensing.jdbc;

import com.documentplatform.database.schema.SchemaCheck;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static com.documentplatform.licensing.jdbc.LicensingSchemaException.Problem.*;

/**
 * The licensing tables (all prefixed {@code lic_}): their SQL files, and the check the app makes at startup.
 *
 * <p><b>Database rule:</b> the tables are created and changed only by the app's schema step, as a separate Flyway run
 * with location {@link #LOCATION} and history table {@link #HISTORY_TABLE}. App startup never creates tables or
 * inserts rows: {@link #verify(DataSource)} only reads, and stops with a specific message if the tables are missing,
 * at another version, or not usable by the app's database user, who needs only SELECT, INSERT, UPDATE and DELETE
 * (fewer on some tables).
 */
public final class LicensingSchema {

    /** Classpath location of the migration files. */
    public static final String LOCATION = "db/platform/licensing";

    /** The Flyway history table of the separate licensing run. */
    public static final String HISTORY_TABLE = "lic_schema_history";

    /** The table version this code needs: the number of the last migration file. */
    public static final int VERSION = 2;

    /** The tables the code reads and writes at runtime. */
    public static final List<String> TABLES = List.of("lic_licence", "lic_last_seen", "lic_clock_reset", "lic_usage",
            "lic_chain_head", "lic_notice_sent", "lic_version_floor");

    /** Holds the version of the files that were run. */
    public static final String VERSION_TABLE = "lic_schema_version";

    private static final List<String> SCRIPTS = List.of("V1__licensing.sql", "V2__licensing_clock_and_versions.sql");
    private static final List<String> RIGHTS = List.of("SELECT", "INSERT", "UPDATE", "DELETE");
    /** Tables the app's user needs fewer rights on (P045, SEC-13). */
    private static final Map<String, List<String>> FEWER_RIGHTS = Map.of(
            "lic_last_seen", List.of("SELECT", "INSERT", "UPDATE"),
            "lic_clock_reset", List.of("SELECT", "INSERT"),
            "lic_version_floor", List.of("SELECT"));
    private static final String RUN_STEP = "run the licensing schema step (Flyway location " + LOCATION
            + ", history table " + HISTORY_TABLE + ") before starting the app";
    private static final SchemaCheck CHECK;

    static {
        SchemaCheck check = SchemaCheck.of("Licensing tables", VERSION_TABLE, VERSION, new SchemaCheck.Codes(
                LIC_TABLES_MISSING, LIC_VERSION_UNKNOWN, LIC_VERSION_OLDER, LIC_VERSION_NEWER, LIC_TABLES_INCOMPLETE,
                LIC_PRIVILEGES_MISSING, LIC_CHECK_FAILED));
        for (String table : TABLES) {
            check = check.table(table, FEWER_RIGHTS.getOrDefault(table, RIGHTS).toArray(String[]::new));
        }
        CHECK = check.runStep(RUN_STEP).grants("grant them to that user as the licensing install guide lists");
    }

    private LicensingSchema() {
    }

    /** File names, in the order they must run. */
    public static List<String> scripts() {
        return SCRIPTS;
    }

    /** The SQL of one migration file. */
    public static String script(String name) {
        if (!SCRIPTS.contains(name)) {
            throw new IllegalArgumentException("Unknown migration file");
        }
        try (InputStream in = LicensingSchema.class.getClassLoader().getResourceAsStream(LOCATION + "/" + name)) {
            if (in == null) {
                throw new IllegalStateException("Migration file missing from the classpath: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Checks, without changing anything, that the licensing tables are there at {@link #VERSION} in the schema the
     * connection uses, and that the connection's user may read and write them.
     *
     * @throws LicensingSchemaException naming exactly what is wrong and what to do
     */
    public static void verify(DataSource dataSource) {
        try {
            CHECK.verify(dataSource);
        } catch (SchemaCheck.Failed f) {
            throw new LicensingSchemaException((LicensingSchemaException.Problem) f.code(), f.getMessage());
        }
    }
}
