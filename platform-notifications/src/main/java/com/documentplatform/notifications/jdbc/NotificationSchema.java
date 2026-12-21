package com.documentplatform.notifications.jdbc;

import com.documentplatform.database.schema.SchemaCheck;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static com.documentplatform.notifications.jdbc.NotificationSchemaException.Problem.CHECK_FAILED;
import static com.documentplatform.notifications.jdbc.NotificationSchemaException.Problem.PRIVILEGES_MISSING;
import static com.documentplatform.notifications.jdbc.NotificationSchemaException.Problem.TABLES_INCOMPLETE;
import static com.documentplatform.notifications.jdbc.NotificationSchemaException.Problem.TABLES_MISSING;
import static com.documentplatform.notifications.jdbc.NotificationSchemaException.Problem.VERSION_NEWER;
import static com.documentplatform.notifications.jdbc.NotificationSchemaException.Problem.VERSION_OLDER;
import static com.documentplatform.notifications.jdbc.NotificationSchemaException.Problem.VERSION_UNKNOWN;

/**
 * The notification tables (all prefixed {@code notif_}): their SQL files, and the check the app makes at startup.
 *
 * <p><b>Database rule:</b> the tables are created and changed only by the app's separate schema step, which the
 * customer runs. With Flyway, add the location {@link #LOCATION}; without, run {@link #scripts()} in order with
 * {@link #script(String)}. App startup never creates tables or inserts rows: it calls {@link #verify(DataSource)},
 * which only reads, and stops with a specific message if the tables are missing, at another version, or not usable by
 * the app's database user. At runtime that user needs only SELECT, INSERT, UPDATE and DELETE on the tables.
 */
public final class NotificationSchema {

    /** Classpath location of the migration files. */
    public static final String LOCATION = "db/platform/notifications";

    /** The table version this code needs: the number of the last migration file. */
    public static final int VERSION = 1;

    /** The tables the code reads and writes at runtime. */
    public static final List<String> TABLES = List.of("notif_tenant", "notif_destination", "notif_event_settings",
            "notif_outbox", "notif_summary_item", "notif_condition", "notif_approval_request");

    /** Holds the version of the files that were run. */
    public static final String VERSION_TABLE = "notif_schema_version";

    private static final List<String> SCRIPTS = List.of("V1__notifications.sql");
    private static final List<String> RIGHTS = List.of("SELECT", "INSERT", "UPDATE", "DELETE");
    private static final String RUN_STEP = "run the schema step (" + LOCATION + ") before starting the app";
    private static final SchemaCheck CHECK;

    static {
        SchemaCheck check = SchemaCheck.of("Notifications tables", VERSION_TABLE, VERSION, new SchemaCheck.Codes(
                TABLES_MISSING, VERSION_UNKNOWN, VERSION_OLDER, VERSION_NEWER, TABLES_INCOMPLETE, PRIVILEGES_MISSING,
                CHECK_FAILED));
        for (String table : TABLES) {
            check = check.table(table, RIGHTS.toArray(String[]::new));
        }
        CHECK = check.runStep(RUN_STEP).grants("grant SELECT, INSERT, UPDATE and DELETE on the notif_ tables (and SELECT "
                + "on " + VERSION_TABLE + ") to that user");
    }

    private NotificationSchema() {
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
        try (InputStream in = NotificationSchema.class.getClassLoader().getResourceAsStream(LOCATION + "/" + name)) {
            if (in == null) {
                throw new IllegalStateException("Migration file missing from the classpath: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Checks, without changing anything, that the notification tables are there at {@link #VERSION} in the schema the
     * connection uses (its search path), and that the connection's user may read and write them.
     *
     * @throws NotificationSchemaException naming exactly what is wrong and what to do
     */
    public static void verify(DataSource dataSource) {
        try {
            CHECK.verify(dataSource);
        } catch (SchemaCheck.Failed f) {
            throw new NotificationSchemaException((NotificationSchemaException.Problem) f.code(), f.getMessage());
        }
    }
}
