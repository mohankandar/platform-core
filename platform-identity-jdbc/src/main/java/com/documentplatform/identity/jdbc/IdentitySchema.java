package com.documentplatform.identity.jdbc;

import com.documentplatform.database.schema.SchemaCheck;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static com.documentplatform.identity.jdbc.IdentitySchemaException.Problem.*;

/**
 * The identity tables (all prefixed {@code idn_}): their SQL files, and the check the app makes at startup.
 *
 * <p><b>Database rule:</b> the tables are created and changed only by the app's schema step, as a separate Flyway run
 * with location {@link #LOCATION} and history table {@link #HISTORY_TABLE}. App startup never creates tables or
 * inserts rows: {@link #verify(DataSource)} only reads, and stops with a specific message if the tables are missing,
 * at another version, or not usable by the app's database user, who needs only SELECT, INSERT, UPDATE and DELETE.
 */
public final class IdentitySchema {

    /** Classpath location of the migration files. */
    public static final String LOCATION = "db/platform/identity";

    /** The Flyway history table of the separate identity run. */
    public static final String HISTORY_TABLE = "idn_schema_history";

    /** The table version this code needs: the number of the last migration file. */
    public static final int VERSION = 6;

    /** The tables the code reads and writes at runtime. */
    public static final List<String> TABLES = List.of("idn_customer", "idn_entity", "idn_login_connection",
            "idn_login_connection_history", "idn_group_grant", "idn_machine_binding", "idn_machine_binding_history",
            "idn_grant_history", "idn_platform_grant");

    /** Insert-only tables (their triggers refuse UPDATE and DELETE): the app's user needs SELECT and INSERT only. */
    public static final List<String> INSERT_ONLY_TABLES = List.of("idn_grant_history", "idn_login_connection_history",
            "idn_machine_binding_history");

    /** Holds the version of the files that were run. */
    public static final String VERSION_TABLE = "idn_schema_version";

    private static final List<String> SCRIPTS = List.of("V1__identity.sql", "V2__machine_binding.sql",
            "V3__grant_history.sql", "V4__platform_grants.sql", "V5__identity_history_and_search_path.sql",
            "V6__test_sign_in.sql");
    private static final List<String> RIGHTS = List.of("SELECT", "INSERT", "UPDATE", "DELETE");
    private static final String RUN_STEP = "run the identity schema step (Flyway location " + LOCATION
            + ", history table " + HISTORY_TABLE + ") before starting the app";
    private static final SchemaCheck CHECK;

    static {
        SchemaCheck check = SchemaCheck.of("Identity tables", VERSION_TABLE, VERSION, new SchemaCheck.Codes(
                IDN_TABLES_MISSING, IDN_VERSION_UNKNOWN, IDN_VERSION_OLDER, IDN_VERSION_NEWER, IDN_TABLES_INCOMPLETE,
                IDN_PRIVILEGES_MISSING, IDN_CHECK_FAILED));
        for (String table : TABLES) {
            check = check.table(table, (INSERT_ONLY_TABLES.contains(table) ? List.of("SELECT", "INSERT") : RIGHTS)
                    .toArray(String[]::new));
        }
        CHECK = check.runStep(RUN_STEP).grants("grant SELECT, INSERT, UPDATE and DELETE on the idn_ tables (and SELECT "
                + "on " + VERSION_TABLE + ") to that user");
    }

    private IdentitySchema() {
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
        try (InputStream in = IdentitySchema.class.getClassLoader().getResourceAsStream(LOCATION + "/" + name)) {
            if (in == null) {
                throw new IllegalStateException("Migration file missing from the classpath: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Checks, without changing anything, that the identity tables are there at {@link #VERSION} in the schema the
     * connection uses, and that the connection's user may read and write them.
     *
     * @throws IdentitySchemaException naming exactly what is wrong and what to do
     */
    public static void verify(DataSource dataSource) {
        try {
            CHECK.verify(dataSource);
        } catch (SchemaCheck.Failed f) {
            throw new IdentitySchemaException((IdentitySchemaException.Problem) f.code(), f.getMessage());
        }
    }
}
