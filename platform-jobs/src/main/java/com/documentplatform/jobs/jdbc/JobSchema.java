package com.documentplatform.jobs.jdbc;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * The job tables: SQL files under {@link #LOCATION}, run by the app's schema step as a separate Flyway run with history
 * table {@link #HISTORY_TABLE}. App startup never creates tables: {@link #verify} checks them.
 */
public final class JobSchema {

    public static final String LOCATION = "db/platform/jobs";
    public static final String HISTORY_TABLE = "job_schema_history";
    public static final int VERSION = 1;
    public static final String VERSION_TABLE = "job_schema_version";
    public static final List<String> TABLES = List.of("job_lease");
    /** The app's database user's rights per table (no DELETE: a job's row stays when the job is removed). */
    public static final Map<String, List<String>> RIGHTS = Map.of("job_lease", List.of("SELECT", "INSERT", "UPDATE"));

    private static final List<String> SCRIPTS = List.of("V1__jobs.sql");

    private JobSchema() {
    }

    /** The migration files, in order. */
    public static List<String> scripts() {
        return SCRIPTS;
    }

    /** The text of one migration file. */
    public static String script(String name) {
        if (!SCRIPTS.contains(name)) throw new IllegalArgumentException("Unknown migration file");
        try (InputStream in = JobSchema.class.getClassLoader().getResourceAsStream(LOCATION + "/" + name)) {
            if (in == null) throw new IllegalStateException("Migration file missing from the classpath: " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
