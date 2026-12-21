package com.documentplatform.database;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Whether a PostgreSQL JDBC address may be used. Everything the app stores crosses the network to the database, so a
 * database on another machine is reached only over TLS that checks the server's certificate and name
 * ({@code sslmode=verify-full}): anything weaker can be read or redirected on the way. A database on this machine (a
 * loopback address) never leaves it and needs no TLS. There is no setting that allows less.
 *
 * <p>Refused wherever they are given: the driver parameters that replace its own check of the server
 * ({@code sslfactory}, {@code sslhostnameverifier}), and the parameters that name the host or a service entry
 * ({@code host}, {@code PGHOST}, {@code port}, {@code PGPORT}, {@code service}, {@code servicefile},
 * {@code PGSERVICEFILE}), in the address and as driver properties beside it: the driver connects to those instead of
 * the host written before the path (or, with none written, takes them from the properties), so {@code localhost}
 * would mean nothing.
 *
 * <p>{@code sslmode} is read as the driver reads it: under that exact name (the driver ignores {@code SSLMODE} or
 * {@code " sslmode"} and falls back to {@code prefer}, which checks nothing), with the value decoded. Any other
 * spelling of it is refused, so the address says one thing.
 *
 * <p>A refusal never repeats the address: it can name internal hosts.
 */
public final class DatabaseAddress {

    private static final String PREFIX = "jdbc:postgresql:";
    /** Driver parameters that replace its own check of the server's certificate or name (one trusts any). */
    private static final Set<String> OWN_SERVER_CHECKS = Set.of("sslfactory", "sslhostnameverifier", "socketfactory");
    private static final String SSLMODE = "sslmode";
    /** Driver parameters the driver connects to instead of the host and port in the address, in lower case. */
    private static final Set<String> HOST_PARAMETERS = Set.of("host", "pghost", "port", "pgport", "service",
            "servicefile", "pgservicefile");
    private static final Pattern IPV4_LOOPBACK = Pattern.compile("127(\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)){3}");

    private DatabaseAddress() {
    }

    /** @throws DatabaseRefusedException when the address may not be used */
    public static void check(String url) {
        Optional<DatabaseRefusedException> problem = problem(url);
        if (problem.isPresent()) throw problem.get();
    }

    /** Why this address may not be used, or empty when it may. */
    public static Optional<DatabaseRefusedException> problem(String url) {
        String value = url == null ? "" : url.trim();
        if (!value.startsWith(PREFIX)) return refused(DatabaseCode.DATABASE_NOT_POSTGRESQL, Map.of());
        String rest = value.substring(PREFIX.length());
        int query = rest.indexOf('?');
        String target = query < 0 ? rest : rest.substring(0, query);
        String parameters = query < 0 ? "" : rest.substring(query + 1);
        String mode = null;
        for (String pair : parameters.split("&")) {
            int eq = pair.indexOf('=');
            String raw = eq < 0 ? pair : pair.substring(0, eq);
            String lower = raw.trim().toLowerCase(Locale.ROOT);
            if (OWN_SERVER_CHECKS.contains(lower)) {
                return refused(DatabaseCode.DATABASE_SERVER_CHECK_REPLACED, Map.of("parameter", lower));
            }
            if (HOST_PARAMETERS.contains(lower)) {
                return refused(DatabaseCode.DATABASE_HOST_IN_PARAMETERS, Map.of("parameter", lower));
            }
            if (lower.equals(SSLMODE)) {
                // The driver reads this name only exactly; any other spelling it ignores, falling back to prefer.
                if (!raw.equals(SSLMODE)) {
                    return refused(DatabaseCode.DATABASE_PARAMETER_MISSPELT, Map.of("parameter", SSLMODE));
                }
                // The driver takes the last value given for a parameter, so the last sslmode decides.
                mode = eq < 0 ? "" : decoded(pair.substring(eq + 1));
            }
        }
        if ("verify-full".equalsIgnoreCase(mode) || onThisMachineOnly(target)) return Optional.empty();
        return refused(DatabaseCode.DATABASE_TLS_REQUIRED, Map.of());
    }

    /**
     * Driver properties given beside the address (for example a pool's data source properties) that weaken the check
     * of the server or name the host.
     *
     * @throws DatabaseRefusedException naming the first such property
     */
    public static void checkDriverProperties(Set<String> names) {
        for (String name : names) {
            String lower = name.trim().toLowerCase(Locale.ROOT);
            if (OWN_SERVER_CHECKS.contains(lower)) {
                throw new DatabaseRefusedException(DatabaseCode.DATABASE_SERVER_CHECK_REPLACED,
                        Map.of("parameter", lower));
            }
            if (HOST_PARAMETERS.contains(lower)) {
                throw new DatabaseRefusedException(DatabaseCode.DATABASE_HOST_IN_PARAMETERS, Map.of("parameter", lower));
            }
        }
    }

    /** The value as the driver reads it: URL-decoded, nothing trimmed; one it cannot decode counts as no mode. */
    private static String decoded(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException undecodable) {
            return "";
        }
    }

    private static Optional<DatabaseRefusedException> refused(DatabaseCode code, Map<String, String> details) {
        return Optional.of(new DatabaseRefusedException(code, details));
    }

    /**
     * True only when every host in the address is a loopback name or number. No host ({@code jdbc:postgresql:db} or
     * {@code jdbc:postgresql:///db}) is the driver's default, this machine. A name is never looked up: a lookup can be
     * answered by someone else.
     */
    private static boolean onThisMachineOnly(String target) {
        if (!target.startsWith("//")) return !target.isEmpty();
        String authority = target.substring(2);
        int slash = authority.indexOf('/');
        if (slash < 0) return false;
        authority = authority.substring(0, slash);
        if (authority.isEmpty()) return true;
        for (String hostAndPort : authority.split(",", -1)) {
            if (!isLoopback(host(hostAndPort))) return false;
        }
        return true;
    }

    private static String host(String hostAndPort) {
        String value = hostAndPort.trim();
        if (value.startsWith("[")) {
            int close = value.indexOf(']');
            return close < 0 ? "" : value.substring(1, close);
        }
        int colon = value.indexOf(':');
        return colon < 0 ? value : value.substring(0, colon);
    }

    private static boolean isLoopback(String host) {
        String name = host.toLowerCase(Locale.ROOT);
        return name.equals("localhost") || name.equals("::1") || IPV4_LOOPBACK.matcher(name).matches();
    }
}
