package com.securedoc.platform.api.config;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

/**
 * Every database connection carries time limits (set on the driver in {@code application.yml}): a statement that runs
 * too long, a transaction left open and idle, and a connection that gets no answer. Without them one slow query or one
 * stuck thread holds a pool connection for ever, and a few of those starve the workers and the screens. A cut
 * statement fails its transaction, which takes the normal retry or failure path.
 *
 * <p>The start stops here, before any bean is made, when a limit is missing or not a whole number of seconds above 0
 * (no limit is not a choice), or when the connection would give up before the server: the server must cut first, so
 * the log says which statement and why.
 */
public final class DatabaseTimeLimitsCheck implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    public static final String STATEMENT = "securedoc.database.statement-timeout-seconds";
    public static final String IDLE_IN_TRANSACTION = "securedoc.database.idle-in-transaction-timeout-seconds";
    public static final String SOCKET = "securedoc.database.socket-timeout-seconds";

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        check(context.getEnvironment());
    }

    static void check(Environment environment) {
        long statement = seconds(environment, STATEMENT);
        seconds(environment, IDLE_IN_TRANSACTION);
        long socket = seconds(environment, SOCKET);
        if (socket <= statement) {
            throw new IllegalStateException(SOCKET + " must be above " + STATEMENT
                    + ", so the database cuts a long statement before the connection gives up on it.");
        }
    }

    private static long seconds(Environment environment, String property) {
        String raw = environment.getProperty(property);
        String value = raw == null ? "" : raw.trim();
        if (value.matches("[0-9]{1,7}") && Long.parseLong(value) > 0) return Long.parseLong(value);
        throw new IllegalStateException(property + " must be a whole number of seconds above 0.");
    }
}
