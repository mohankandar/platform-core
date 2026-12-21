package com.documentplatform.database;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The time limits every database connection carries: a statement that runs too long, a transaction left open and idle,
 * and a connection that gets no answer. Without them one slow query or one stuck thread holds a pool connection for
 * ever, and a few of those starve the workers and the screens. A cut statement fails its transaction, which takes the
 * app's normal retry or failure path. A longer limit for one known long statement is set inside its own transaction
 * with {@code SET LOCAL statement_timeout}, by name, never for the whole pool.
 *
 * <p>Each limit is whole seconds above 0 and at most the platform's ({@link #PLATFORM}, also the default): an app may
 * cut sooner, never later, and no limit is not a choice. The connection waits longer than the statement limit, so the
 * database cuts first and its log says which statement and why.
 *
 * @param statement         longest a statement may run ({@code statement_timeout})
 * @param idleInTransaction longest a transaction may sit open and idle ({@code idle_in_transaction_session_timeout})
 * @param socket            longest the connection waits for an answer (the driver's {@code socketTimeout})
 */
public record DatabaseTimeLimits(Duration statement, Duration idleInTransaction, Duration socket) {

    /** The driver properties that carry the limits; an address or a pool setting that sets them is refused. */
    public static final Set<String> DRIVER_PROPERTIES = Set.of("options", "socketTimeout");

    private static final Duration MAX_STATEMENT = Duration.ofSeconds(120);
    private static final Duration MAX_IDLE_IN_TRANSACTION = Duration.ofSeconds(600);
    private static final Duration MAX_SOCKET = Duration.ofSeconds(150);

    /** The platform's limits: the defaults, and the longest an app may set. */
    public static final DatabaseTimeLimits PLATFORM =
            new DatabaseTimeLimits(MAX_STATEMENT, MAX_IDLE_IN_TRANSACTION, MAX_SOCKET);

    /** @throws DatabaseRefusedException when a limit is missing, not whole seconds above 0, too long or out of order */
    public DatabaseTimeLimits {
        seconds("statement-timeout", statement, MAX_STATEMENT);
        seconds("idle-in-transaction-timeout", idleInTransaction, MAX_IDLE_IN_TRANSACTION);
        seconds("socket-timeout", socket, MAX_SOCKET);
        if (socket.compareTo(statement) <= 0) {
            throw new DatabaseRefusedException(DatabaseCode.DATABASE_TIME_LIMITS_OUT_OF_ORDER, Map.of());
        }
    }

    /** The driver properties that set these limits on every connection. */
    public Map<String, String> driverProperties() {
        return Map.of("options", "-c statement_timeout=" + statement.toSeconds() + "s"
                        + " -c idle_in_transaction_session_timeout=" + idleInTransaction.toSeconds() + "s",
                "socketTimeout", Long.toString(socket.toSeconds()));
    }

    /**
     * Refuses an address that sets the limits' driver properties itself: the driver lets the address win over the
     * properties given beside it.
     *
     * @throws DatabaseRefusedException naming the parameter
     */
    public static void checkAddress(String url) {
        String value = url == null ? "" : url;
        int query = value.indexOf('?');
        if (query < 0) return;
        for (String pair : value.substring(query + 1).split("&")) {
            int eq = pair.indexOf('=');
            String name = (eq < 0 ? pair : pair.substring(0, eq)).trim();
            for (String property : DRIVER_PROPERTIES) {
                if (name.equalsIgnoreCase(property)) {
                    throw new DatabaseRefusedException(DatabaseCode.DATABASE_TIME_LIMITS_REPLACED,
                            Map.of("setting", "the database address's parameter " + property));
                }
            }
        }
    }

    private static void seconds(String limit, Duration value, Duration longest) {
        if (value == null || value.isNegative() || value.isZero() || value.getNano() != 0
                || value.compareTo(longest) > 0) {
            throw new DatabaseRefusedException(DatabaseCode.DATABASE_TIME_LIMIT_INVALID, Map.of("limit", limit,
                    "longest", longest.toSeconds() + "s"));
        }
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "statement %ds, idle in a transaction %ds, no answer %ds",
                statement.toSeconds(), idleInTransaction.toSeconds(), socket.toSeconds());
    }
}
