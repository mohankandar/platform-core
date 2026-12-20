package com.documentplatform.database.spring;

import com.documentplatform.database.DatabaseTimeLimits;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.convert.DurationUnit;

import java.time.Duration;
import java.time.temporal.ChronoUnit;

/**
 * The time limits of every database connection, {@code platform.database.*}. A bare number is seconds. Each is at most
 * the platform's ({@link DatabaseTimeLimits#PLATFORM}, also the default); shorter is allowed.
 *
 * <pre>
 * platform.database.statement-timeout=120s
 * platform.database.idle-in-transaction-timeout=600s
 * platform.database.socket-timeout=150s     # above statement-timeout
 * </pre>
 */
@ConfigurationProperties(prefix = DatabaseProperties.PREFIX)
public class DatabaseProperties {

    public static final String PREFIX = "platform.database";

    /** Longest a statement may run. */
    @DurationUnit(ChronoUnit.SECONDS)
    private Duration statementTimeout = DatabaseTimeLimits.PLATFORM.statement();
    /** Longest a transaction may sit open and idle. */
    @DurationUnit(ChronoUnit.SECONDS)
    private Duration idleInTransactionTimeout = DatabaseTimeLimits.PLATFORM.idleInTransaction();
    /** Longest the connection waits for an answer; above the statement limit, so the database cuts first. */
    @DurationUnit(ChronoUnit.SECONDS)
    private Duration socketTimeout = DatabaseTimeLimits.PLATFORM.socket();

    public Duration getStatementTimeout() {
        return statementTimeout;
    }

    public void setStatementTimeout(Duration statementTimeout) {
        this.statementTimeout = statementTimeout;
    }

    public Duration getIdleInTransactionTimeout() {
        return idleInTransactionTimeout;
    }

    public void setIdleInTransactionTimeout(Duration idleInTransactionTimeout) {
        this.idleInTransactionTimeout = idleInTransactionTimeout;
    }

    public Duration getSocketTimeout() {
        return socketTimeout;
    }

    public void setSocketTimeout(Duration socketTimeout) {
        this.socketTimeout = socketTimeout;
    }

    /** @throws com.documentplatform.database.DatabaseRefusedException when a limit may not be used */
    DatabaseTimeLimits limits() {
        return new DatabaseTimeLimits(statementTimeout, idleInTransactionTimeout, socketTimeout);
    }
}
