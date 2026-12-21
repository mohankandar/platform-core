package com.documentplatform.fields.jdbc;

import com.documentplatform.database.schema.SchemaCheck;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.documentplatform.fields.jdbc.FieldSchemaException.Problem.*;

/**
 * The field tables (all prefixed {@code fld_}): their SQL files, and the check the app makes at startup.
 *
 * <p><b>Database rule:</b> the tables are created and changed only by the app's schema step, as a separate Flyway run
 * with location {@link #LOCATION} and history table {@link #HISTORY_TABLE}. App startup never creates tables or
 * inserts rows: {@link #verify(DataSource)} only reads, and stops with a specific message if the tables are missing,
 * at another version, or not usable by the app's database user, who needs only data rights (DML).
 */
public final class FieldSchema {

    /** Classpath location of the migration files. */
    public static final String LOCATION = "db/platform/fields";

    /** The Flyway history table of the separate fields run. */
    public static final String HISTORY_TABLE = "fld_schema_history";

    /** The table version this code needs: the number of the last migration file. */
    public static final int VERSION = 4;

    /** The tables the code reads and writes at runtime. */
    public static final List<String> TABLES = List.of("fld_field_definition", "fld_field_definition_history",
            "fld_field_extension", "fld_record", "fld_value");

    /**
     * The optional file the DBA runs (as the owner of the fld_ tables) to add partial search later, when pg_trgm was
     * not available at the schema step. Not a Flyway file.
     */
    public static final String PARTIAL_SEARCH_SCRIPT = "db/platform/fields-optional/partial-search.sql";

    /** The trigram index partial search uses; without it partial search works as prefix search. */
    public static final String PARTIAL_SEARCH_INDEX = "fld_value_partial";

    /** Holds the version of the files that were run. */
    public static final String VERSION_TABLE = "fld_schema_version";

    /** The rights the code uses on each table (the install guide grants all four DML rights on every table). */
    private static final Map<String, List<String>> RIGHTS = rights();

    private static final List<String> SCRIPTS = List.of("V1__fields.sql", "V2__fields_search_path.sql",
            "V3__fields_option_names.sql", "V4__fields_wrap_key.sql");
    private static final String RUN_STEP = "run the fields schema step (Flyway location " + LOCATION
            + ", history table " + HISTORY_TABLE + ") before starting the app";
    private static final SchemaCheck CHECK;

    static {
        SchemaCheck check = SchemaCheck.of("Field tables", VERSION_TABLE, VERSION, new SchemaCheck.Codes(
                FLD_TABLES_MISSING, FLD_VERSION_UNKNOWN, FLD_VERSION_OLDER, FLD_VERSION_NEWER, FLD_TABLES_INCOMPLETE,
                FLD_PRIVILEGES_MISSING, FLD_CHECK_FAILED));
        for (Map.Entry<String, List<String>> e : RIGHTS.entrySet()) {
            check = check.table(e.getKey(), e.getValue().toArray(String[]::new));
        }
        CHECK = check.runStep(RUN_STEP).grants("grant SELECT, INSERT, UPDATE and DELETE on the fld_ tables (and SELECT "
                + "on " + VERSION_TABLE + ") to that user");
    }

    private FieldSchema() {
    }

    private static Map<String, List<String>> rights() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put("fld_field_definition", List.of("SELECT", "INSERT", "UPDATE"));
        m.put("fld_field_definition_history", List.of("SELECT", "INSERT"));
        m.put("fld_field_extension", List.of("SELECT", "INSERT", "UPDATE", "DELETE"));
        m.put("fld_record", List.of("SELECT", "INSERT", "UPDATE", "DELETE"));
        m.put("fld_value", List.of("SELECT", "INSERT", "DELETE"));
        return m;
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
        try (InputStream in = FieldSchema.class.getClassLoader().getResourceAsStream(LOCATION + "/" + name)) {
            if (in == null) {
                throw new IllegalStateException("Migration file missing from the classpath: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Checks, without changing anything, that the field tables are there at {@link #VERSION} in the schema the
     * connection uses, and that the connection's user may read and write them.
     *
     * @throws FieldSchemaException naming exactly what is wrong and what to do
     */
    public static void verify(DataSource dataSource) {
        try {
            CHECK.verify(dataSource);
        } catch (SchemaCheck.Failed f) {
            throw new FieldSchemaException((FieldSchemaException.Problem) f.code(), f.getMessage());
        }
    }
}
