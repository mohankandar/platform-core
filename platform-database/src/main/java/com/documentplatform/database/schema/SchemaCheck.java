package com.documentplatform.database.schema;

import com.documentplatform.errors.HasPlatformCode;
import com.documentplatform.errors.PlatformCode;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The start-up check of a module's tables in the app's PostgreSQL database, shared by every module that keeps tables
 * there. It only reads, and refuses with the module's own code at the first of these, in this order:
 * <ol>
 *   <li>the version table is missing: {@code tablesMissing} when none of the tables is there either, else
 *       {@code versionUnknown};</li>
 *   <li>the app's user may not read the version table: {@code privilegesMissing};</li>
 *   <li>the version table is empty: {@code versionUnknown};</li>
 *   <li>its highest version is older or newer than expected: {@code versionOlder} / {@code versionNewer};</li>
 *   <li>a table or function is missing at that version: {@code tablesIncomplete};</li>
 *   <li>the app's user lacks a right on a table or function: {@code privilegesMissing}, naming every grant;</li>
 *   <li>the check itself failed (no connection, a refused query): {@code checkFailed}, with the SQL state only.</li>
 * </ol>
 * A missing optional index and, with {@link #dmlOnly()}, a user that owns a table or may create objects in the schema,
 * are facts in the {@link Result}, never a refusal: the module logs them with its own code. No message names the
 * database's address, port or login.
 *
 * <pre>
 * SchemaCheck.of("Job tables", "job_schema_version", 1, codes)
 *         .table("job_lease", "SELECT", "INSERT", "UPDATE")
 *         .runStep("run the jobs schema step (Flyway location db/platform/jobs, history table job_schema_history)")
 *         .verify(dataSource);
 * </pre>
 * Each method that declares something returns a new check, so a module may keep one in a constant. Names are matched
 * the way the module's SQL creates them: unquoted, in the schema the app's connection uses.
 */
public final class SchemaCheck {

    /** The module's own codes, one per refusal: no code name changes when a module moves onto this check. */
    public record Codes(PlatformCode tablesMissing, PlatformCode versionUnknown, PlatformCode versionOlder,
                        PlatformCode versionNewer, PlatformCode tablesIncomplete, PlatformCode privilegesMissing,
                        PlatformCode checkFailed) {
        public Codes {
            Objects.requireNonNull(tablesMissing, "tablesMissing");
            Objects.requireNonNull(versionUnknown, "versionUnknown");
            Objects.requireNonNull(versionOlder, "versionOlder");
            Objects.requireNonNull(versionNewer, "versionNewer");
            Objects.requireNonNull(tablesIncomplete, "tablesIncomplete");
            Objects.requireNonNull(privilegesMissing, "privilegesMissing");
            Objects.requireNonNull(checkFailed, "checkFailed");
        }
    }

    /**
     * What the check found besides a refusal.
     *
     * @param missingOptionalIndexes the optional indexes that are not there, in the order declared
     * @param ownedTables            with {@link #dmlOnly()}: the checked tables the app's user owns (or a role it is a
     *                               member of owns); else empty
     * @param mayCreateInSchema      with {@link #dmlOnly()}: whether the app's user may create objects in its schema;
     *                               else false
     */
    public record Result(List<String> missingOptionalIndexes, List<String> ownedTables, boolean mayCreateInSchema) {
        public Result {
            missingOptionalIndexes = List.copyOf(missingOptionalIndexes);
            ownedTables = List.copyOf(ownedTables);
        }

        /** The user could change the tables' shape: it owns one, or may create objects in the schema. */
        public boolean userTooPowerful() {
            return !ownedTables.isEmpty() || mayCreateInSchema;
        }
    }

    /** A refusal with the module's code; the message names tables, rights, versions and SQL states only. */
    public static final class Failed extends RuntimeException implements HasPlatformCode {
        private final PlatformCode code;

        Failed(PlatformCode code, String message) {
            super(message, null, false, true);
            this.code = code;
        }

        public PlatformCode code() {
            return code;
        }

        @Override
        public PlatformCode platformCode() {
            return code;
        }
    }

    private static final Pattern NAME = Pattern.compile("[a-z_][a-z0-9_]{0,62}");
    private static final Pattern SIGNATURE = Pattern.compile("[a-z_][a-z0-9_]{0,62}\\([a-z0-9_ ,\\[\\]]*\\)");
    private static final Set<String> TABLE_RIGHTS =
            Set.of("SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER");

    private final String label;
    private final String versionTable;
    private final int version;
    private final Codes codes;
    private final Map<String, List<String>> tables;
    private final Map<String, String> functions;
    private final List<String> optionalIndexes;
    private final String runStep;
    private final String grants;
    private final boolean dmlOnly;

    private SchemaCheck(String label, String versionTable, int version, Codes codes, Map<String, List<String>> tables,
                        Map<String, String> functions, List<String> optionalIndexes, String runStep, String grants,
                        boolean dmlOnly) {
        this.label = label;
        this.versionTable = versionTable;
        this.version = version;
        this.codes = codes;
        this.tables = tables;
        this.functions = functions;
        this.optionalIndexes = optionalIndexes;
        this.runStep = runStep;
        this.grants = grants;
        this.dmlOnly = dmlOnly;
    }

    /**
     * @param label        the module's words for its tables, for example "Integration tables"
     * @param versionTable the table whose highest {@code version} is the schema's version
     * @param version      the version this code expects, at least 1
     */
    public static SchemaCheck of(String label, String versionTable, int version, Codes codes) {
        if (label == null || label.isBlank()) throw new IllegalArgumentException("A label is needed");
        requireName(versionTable);
        if (version < 1) throw new IllegalArgumentException("The expected version must be at least 1");
        return new SchemaCheck(label.strip(), versionTable, version, Objects.requireNonNull(codes, "codes"), Map.of(),
                Map.of(), List.of(), null, null, false);
    }

    /** A table the module needs, and the rights the app's user needs on it (at least one). */
    public SchemaCheck table(String name, String... rights) {
        requireName(name);
        if (rights == null || rights.length == 0) throw new IllegalArgumentException("A table needs at least one right");
        List<String> r = new ArrayList<>();
        for (String right : rights) {
            if (!TABLE_RIGHTS.contains(right)) throw new IllegalArgumentException("Not a table right: " + right);
            if (!r.contains(right)) r.add(right);
        }
        Map<String, List<String>> t = new LinkedHashMap<>(tables);
        t.put(name, List.copyOf(r));
        return new SchemaCheck(label, versionTable, version, codes, java.util.Collections.unmodifiableMap(t), functions,
                optionalIndexes, runStep, grants, dmlOnly);
    }

    /** A function the module needs at this version, for example {@code "mg_purge_measures(integer)"}, with EXECUTE. */
    public SchemaCheck function(String signature, String right) {
        if (signature == null || !SIGNATURE.matcher(signature).matches()) {
            throw new IllegalArgumentException("Not a function signature: name(argument types)");
        }
        if (!"EXECUTE".equals(right)) throw new IllegalArgumentException("A function's right is EXECUTE");
        Map<String, String> f = new LinkedHashMap<>(functions);
        f.put(signature, right);
        return new SchemaCheck(label, versionTable, version, codes, tables, java.util.Collections.unmodifiableMap(f),
                optionalIndexes, runStep, grants, dmlOnly);
    }

    /** An index the module works without (more slowly); a missing one is listed in the {@link Result}. */
    public SchemaCheck optionalIndex(String name) {
        requireName(name);
        List<String> i = new ArrayList<>(optionalIndexes);
        if (!i.contains(name)) i.add(name);
        return new SchemaCheck(label, versionTable, version, codes, tables, functions, List.copyOf(i), runStep, grants,
                dmlOnly);
    }

    /** What IT does to create or bring up the tables, ending a refusal's message (no full stop). */
    public SchemaCheck runStep(String text) {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("The run step needs words");
        return new SchemaCheck(label, versionTable, version, codes, tables, functions, optionalIndexes, text.strip(),
                grants, dmlOnly);
    }

    /** The module's own words for the grants (no full stop); by default they are built from the declared rights. */
    public SchemaCheck grants(String text) {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("The grants need words");
        return new SchemaCheck(label, versionTable, version, codes, tables, functions, optionalIndexes, runStep,
                text.strip(), dmlOnly);
    }

    /** Also find whether the app's user owns a checked table or may create objects in its schema (one more query). */
    public SchemaCheck dmlOnly() {
        return new SchemaCheck(label, versionTable, version, codes, tables, functions, optionalIndexes, runStep, grants,
                true);
    }

    /**
     * Checks, without changing anything, that the tables are there at the expected version and usable by the
     * connection's user.
     *
     * @throws Failed with the module's code at the first problem
     */
    public Result verify(DataSource dataSource) {
        if (tables.isEmpty()) throw new IllegalStateException("Declare at least one table before verifying");
        if (runStep == null) throw new IllegalStateException("Declare the run step before verifying");
        Objects.requireNonNull(dataSource, "dataSource");
        try (Connection c = dataSource.getConnection()) {
            List<String> missing = new ArrayList<>();
            for (String t : tables.keySet()) {
                if (!exists(c, t)) missing.add(t);
            }
            if (!exists(c, versionTable)) {
                if (missing.size() == tables.size()) {
                    throw new Failed(codes.tablesMissing(), label + " missing (expected version " + version + "): "
                            + String.join(", ", missing) + (missing.size() == 1 ? " does" : " do")
                            + " not exist in the database schema the app connects to; "
                            + runStep + ".");
                }
                throw new Failed(codes.versionUnknown(), label + " at an unknown version (table " + versionTable
                        + " missing), expected version " + version + ": " + runStep + ".");
            }
            requireRights(c, versionTable, List.of("SELECT"));
            int found = highestVersion(c);
            if (found < version) {
                throw new Failed(codes.versionOlder(), label + " at version " + found + ", expected version " + version
                        + ": " + runStep + ".");
            }
            if (found > version) {
                throw new Failed(codes.versionNewer(), label + " at version " + found + ", newer than this app expects "
                        + "(version " + version + "): install the app release that matches the database, or restore "
                        + "the database.");
            }
            for (String f : functions.keySet()) {
                if (!functionExists(c, f)) missing.add("function " + f);
            }
            if (!missing.isEmpty()) {
                throw new Failed(codes.tablesIncomplete(), label + " missing at version " + found + ": "
                        + String.join(", ", missing) + "; " + runStep + ".");
            }
            for (Map.Entry<String, List<String>> e : tables.entrySet()) {
                requireRights(c, e.getKey(), e.getValue());
            }
            for (String f : functions.keySet()) {
                requireExecute(c, f);
            }
            List<String> noIndex = new ArrayList<>();
            for (String i : optionalIndexes) {
                if (!exists(c, i)) noIndex.add(i);
            }
            if (!dmlOnly) return new Result(noIndex, List.of(), false);
            return new Result(noIndex, ownedTables(c), mayCreate(c));
        } catch (SQLException e) {
            throw new Failed(codes.checkFailed(), label + " could not be checked: the database could not be reached or "
                    + "refused the check (SQL state " + e.getSQLState() + ").");
        }
    }

    private int highestVersion(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("select max(version) from " + versionTable);
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            int v = rs.getInt(1);
            if (rs.wasNull()) {
                throw new Failed(codes.versionUnknown(), label + " at an unknown version (" + versionTable
                        + " is empty), expected version " + version + ": " + runStep + ".");
            }
            return v;
        }
    }

    private static boolean exists(Connection c, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("select to_regclass(?) is not null")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getBoolean(1);
            }
        }
    }

    private static boolean functionExists(Connection c, String signature) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("select to_regprocedure(?) is not null")) {
            ps.setString(1, signature);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getBoolean(1);
            }
        }
    }

    private void requireRights(Connection c, String table, List<String> rights) throws SQLException {
        List<String> lacking = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("select has_table_privilege(to_regclass(?), ?)")) {
            for (String right : rights) {
                ps.setString(1, table);
                ps.setString(2, right);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    if (!rs.getBoolean(1)) lacking.add(right);
                }
            }
        }
        if (!lacking.isEmpty()) {
            throw new Failed(codes.privilegesMissing(), "The app's database user lacks " + String.join(", ", lacking)
                    + " on " + table + ": " + grantWords() + ".");
        }
    }

    private void requireExecute(Connection c, String signature) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("select has_function_privilege(to_regprocedure(?), 'EXECUTE')")) {
            ps.setString(1, signature);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (!rs.getBoolean(1)) {
                    throw new Failed(codes.privilegesMissing(), "The app's database user lacks EXECUTE on function "
                            + signature + ": " + grantWords() + ".");
                }
            }
        }
    }

    /** "grant SELECT, INSERT on a, SELECT on b and SELECT on v to that user", or the module's own words. */
    private String grantWords() {
        if (grants != null) return grants;
        List<String> parts = new ArrayList<>();
        tables.forEach((t, r) -> parts.add(String.join(", ", r) + " on " + t));
        functions.keySet().forEach(f -> parts.add("EXECUTE on function " + f));
        parts.add("SELECT on " + versionTable);
        String last = parts.remove(parts.size() - 1);
        return "grant " + String.join(", ", parts) + " and " + last + " to that user";
    }

    private List<String> ownedTables(Connection c) throws SQLException {
        List<String> checked = new ArrayList<>(tables.keySet());
        checked.add(versionTable);
        List<String> owned = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("select pg_has_role(current_user, c.relowner, 'MEMBER') "
                + "from pg_class c where c.oid = to_regclass(?)")) {
            for (String t : checked) {
                ps.setString(1, t);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && rs.getBoolean(1)) owned.add(t);
                }
            }
        }
        return owned;
    }

    private static boolean mayCreate(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "select coalesce(has_schema_privilege(current_schema(), 'CREATE'), false)");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getBoolean(1);
        }
    }

    private static void requireName(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Not an unquoted lower-case name: letters, digits and _");
        }
    }
}
