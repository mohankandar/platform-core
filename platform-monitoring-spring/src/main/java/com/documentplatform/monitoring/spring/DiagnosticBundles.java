package com.documentplatform.monitoring.spring;

import com.documentplatform.errors.FailureLog;
import com.documentplatform.monitoring.CheckResult;
import com.documentplatform.monitoring.DependencyStatus;
import com.documentplatform.monitoring.DiagnosticBundle;
import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.OutputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Builds the diagnostic bundle for the app's Support screen (a download for an offline customer to send): the
 * configuration from the app's own property sources (the JVM's and the OS environment's left out), secrets removed;
 * the latest check results; the last {@value #FAILURES} failures; the platform schema versions read from their
 * version tables.
 */
public final class DiagnosticBundles {

    public static final int FAILURES = 50;
    /**
     * The version table of every platform schema (P040, install-monitoring-5: model governance's was missing; jobs'
     * since 1.5.0).
     */
    static final List<String> VERSION_TABLES = List.of("idn_schema_version", "lic_schema_version",
            "notif_schema_version", "fld_schema_version", "erl_schema_version", "int_schema_version",
            "mg_schema_version", "job_schema_version");

    private final DependencyStatus status;
    private final Environment env;
    private final DataSource ds;
    private final AppVersions app;
    private final List<String> appPrefixes;
    private final List<Pattern> includedImports;

    DiagnosticBundles(DependencyStatus status, Environment env, DataSource ds, AppVersions app,
                      List<String> appPrefixes, List<String> includeImports) {
        this.appPrefixes = appPrefixes.stream().filter(p -> !p.isBlank()).toList();
        this.includedImports = includeImports.stream().filter(p -> !p.isBlank()).map(DiagnosticBundles::fileName)
                .toList();
        this.status = status;
        this.env = env;
        this.ds = ds;
        this.app = app;
    }

    /** Writes the bundle (a zip) to {@code sink}. */
    public DiagnosticBundle.Written write(OutputStream sink) throws IOException {
        return DiagnosticBundle.build(sink, inputs(status.results()));
    }

    DiagnosticBundle.Inputs inputs(List<CheckResult> results) {
        return new DiagnosticBundle.Inputs(app.get(), configuration(), results, FailureLog.recent(FAILURES),
                schemaVersions(), leftOutSources());
    }

    /** The property names the bundle may hold; the app adds its own with platform.monitoring.bundle-properties. */
    static final List<String> PROPERTY_PREFIXES = List.of("platform.", "spring.application.", "server.", "management.");

    /**
     * The app's configuration, by an allow-list of sources and of names: the app's own application files, the command
     * line and spring.application.json, and imported files the app names; never a config tree (mounted secret files), a
     * vault or config server, the system properties or the environment; and only names under {@link #PROPERTY_PREFIXES}
     * or the app's own prefixes. What is left is scrubbed as well.
     */
    Map<String, String> configuration() {
        Map<String, String> out = new TreeMap<>();
        if (env instanceof ConfigurableEnvironment c) {
            for (PropertySource<?> s : c.getPropertySources()) {
                if (!allowedSource(s) || !(s instanceof EnumerablePropertySource<?> e)) continue;
                for (String key : e.getPropertyNames()) {
                    if (out.containsKey(key) || !allowedName(key)) continue;
                    Object v = e.getProperty(key);
                    out.put(key, v == null ? "" : String.valueOf(v));
                }
            }
        }
        return out;
    }

    /** The names of the sources {@link #configuration} does not read, in their order. */
    List<String> leftOutSources() {
        if (!(env instanceof ConfigurableEnvironment c)) return List.of();
        return c.getPropertySources().stream().filter(s -> !allowedSource(s)).map(PropertySource::getName)
                .filter(n -> !n.equals(ALL_SOURCES_VIEW)).toList();
    }

    /** Spring Boot's view over all the other sources; not a source of its own. */
    private static final String ALL_SOURCES_VIEW = "configurationProperties";

    /**
     * How Spring Boot names the source of a configuration file: the file in brackets, then the location it was asked
     * for. The location tells the app's own files from imported ones, which may have the same file name.
     */
    private static final Pattern CONFIG_FILE = Pattern.compile(
            "Config resource '.*?([^/\\\\\\[]+)]' via location '(?:optional:)?(.*)'(?: \\(document #\\d+\\))?");
    private static final Pattern APPLICATION_FILE = Pattern.compile("application(?:-.+)?\\.(?:properties|ya?ml)");
    /** Where Spring Boot looks for the app's files when no other location is set. */
    private static final Set<String> DEFAULT_LOCATIONS = Set.of("classpath:/", "classpath:/config/", "file:./",
            "file:./config/", "file:./config/*/");

    private boolean allowedSource(PropertySource<?> s) {
        String n = s.getName().toLowerCase(Locale.ROOT);
        if (n.contains("vault") || n.contains("configtree") || n.contains("config tree") || n.contains("secret")) {
            return false;
        }
        if (n.equals("commandlineargs") || n.equals("spring.application.json")) return true;
        Matcher file = CONFIG_FILE.matcher(s.getName());
        if (!(s instanceof OriginTrackedMapPropertySource) || !file.matches()) return false;
        String name = file.group(1);
        return DEFAULT_LOCATIONS.contains(file.group(2)) && APPLICATION_FILE.matcher(name).matches()
                || includedImports.stream().anyMatch(p -> p.matcher(name).matches());
    }

    /** A file name with {@code *} for any characters, as a pattern. */
    private static Pattern fileName(String wildcard) {
        return Pattern.compile(Arrays.stream(wildcard.trim().split("\\*", -1)).map(Pattern::quote)
                .collect(Collectors.joining(".*")));
    }

    private boolean allowedName(String key) {
        return PROPERTY_PREFIXES.stream().anyMatch(key::startsWith) || appPrefixes.stream().anyMatch(key::startsWith);
    }

    Map<String, String> schemaVersions() {
        Map<String, String> out = new LinkedHashMap<>();
        if (ds == null) return out;
        try (Connection c = ds.getConnection()) {
            for (String t : VERSION_TABLES) {
                try (PreparedStatement ps = c.prepareStatement("select to_regclass(?) is not null")) {
                    ps.setString(1, t);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || !rs.getBoolean(1)) continue;
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("select max(version) from " + t);
                     ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) out.put(t, String.valueOf(rs.getObject(1)));
                }
            }
        } catch (SQLException e) {
            out.put("database", "not readable (SQL state " + e.getSQLState() + ")");
        }
        return out;
    }
}
