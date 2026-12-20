package com.securedoc.platform.api.config;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * File names, case data and the audit cross the network to the database, so a database on another machine is reached
 * only over TLS that checks the server's certificate and name ({@code sslmode=verify-full}): anything weaker can be
 * read or redirected on the way. A database on this machine (a loopback address) never leaves it and needs no TLS.
 * The start stops here, before any bean is made, with one plain sentence; there is no setting that allows less, and
 * the driver parameters that replace its own check of the server ({@code sslfactory}, {@code sslhostnameverifier})
 * are refused wherever they are given.
 * The install commands apply the same rule to their own database address.
 */
public final class DatabaseTlsCheck implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    public static final String PROPERTY = "spring.datasource.url";
    private static final String PREFIX = "jdbc:postgresql:";
    /** Driver parameters that replace its own check of the server's certificate or name (one trusts any). */
    private static final Set<String> OWN_SERVER_CHECKS = Set.of("sslfactory", "sslhostnameverifier");
    private static final Pattern IPV4_LOOPBACK = Pattern.compile("127(\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)){3}");

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        check(context.getEnvironment());
    }

    static void check(Environment environment) {
        String url = environment.getProperty(PROPERTY);
        // No address at all is the data source's own start failure, with its own message.
        if (url == null || url.isBlank()) return;
        problem(url.trim()).ifPresent(problem -> {
            throw new IllegalStateException(PROPERTY + ": " + problem);
        });
        for (String parameter : OWN_SERVER_CHECKS) {
            if (environment.containsProperty("spring.datasource.hikari.data-source-properties." + parameter)) {
                throw new IllegalStateException("spring.datasource.hikari.data-source-properties." + parameter
                        + ": " + OWN_CHECK_REFUSED);
            }
        }
    }

    private static final String OWN_CHECK_REFUSED = "the database driver checks the server's certificate and name"
            + " itself; remove this parameter and start again.";

    /**
     * Why this database address may not be used, or empty when it may. The address itself is never repeated: it can
     * name internal hosts.
     */
    public static Optional<String> problem(String url) {
        if (!url.startsWith(PREFIX)) {
            return Optional.of("LexaVault uses a PostgreSQL database only: give a jdbc:postgresql: address.");
        }
        String rest = url.substring(PREFIX.length());
        int query = rest.indexOf('?');
        String target = query < 0 ? rest : rest.substring(0, query);
        String parameters = query < 0 ? "" : rest.substring(query + 1);
        if (replacesTheServerCheck(parameters)) return Optional.of(OWN_CHECK_REFUSED);
        if (verifiesTheServer(parameters)) return Optional.empty();
        if (onThisMachineOnly(target)) return Optional.empty();
        return Optional.of("a database on another machine is reached only over TLS that checks the server: add"
                + " sslmode=verify-full (and sslrootcert, the CA that signed the database's certificate) to the"
                + " database address and start again.");
    }

    private static boolean replacesTheServerCheck(String parameters) {
        for (String pair : parameters.split("&")) {
            int eq = pair.indexOf('=');
            String name = (eq < 0 ? pair : pair.substring(0, eq)).trim().toLowerCase(Locale.ROOT);
            if (OWN_SERVER_CHECKS.contains(name)) return true;
        }
        return false;
    }

    /** The driver takes the last value given for a parameter, so the last {@code sslmode} decides. */
    private static boolean verifiesTheServer(String parameters) {
        String mode = null;
        for (String pair : parameters.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).trim().equalsIgnoreCase("sslmode")) {
                mode = pair.substring(eq + 1).trim().toLowerCase(Locale.ROOT);
            }
        }
        return "verify-full".equals(mode);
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
