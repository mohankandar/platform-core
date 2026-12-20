package com.documentplatform.database.spring;

import com.documentplatform.database.DatabaseAddress;
import com.documentplatform.database.DatabaseCode;
import com.documentplatform.database.DatabaseRefusedException;
import com.documentplatform.database.DatabaseTimeLimits;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.core.Ordered;

import javax.sql.DataSource;
import java.lang.System.Logger.Level;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * Every Hikari pool of the app, the one Spring Boot makes and the app's own, before it opens a connection: its address
 * passes {@link DatabaseAddress}, and the time limits are set on its driver. A pool whose own settings would replace
 * the limits is refused rather than overwritten, so nothing changes without the app knowing. Runs after the pool's
 * {@code spring.datasource.hikari.*} settings are bound, and before the pool starts (it starts on its first connection).
 *
 * <p>Another kind of {@link DataSource} is not changed: it is named in the log once, as one this module cannot check.
 */
final class DatabasePools implements BeanPostProcessor, Ordered {

    private static final System.Logger LOG = System.getLogger(DatabasePools.class.getName());
    /** Settings that would change the limits for every connection of the pool. */
    private static final String[] LIMIT_NAMES = {"statement_timeout", "idle_in_transaction_session_timeout"};

    private final DatabaseTimeLimits limits;

    DatabasePools(DatabaseTimeLimits limits) {
        this.limits = limits;
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String name) {
        if (bean instanceof HikariDataSource pool) {
            guard(pool, name);
        } else if (bean instanceof DataSource other) {
            HikariDataSource inside = poolInside(other);
            if (inside != null) {
                // Something else wrapped the pool (tracing, a proxy): the pool inside gets the same check and limits.
                guard(inside, name);
            } else {
                LOG.log(Level.WARNING, "The DataSource bean {0} is not a Hikari pool: its address and time limits are "
                        + "not checked here. Build it with DatabaseAddress.check and "
                        + "DatabaseTimeLimits.driverProperties() (docs/install/database.md).", name);
            }
        }
        return bean;
    }

    private void guard(HikariDataSource pool, String name) {
        String url = pool.getJdbcUrl();
        if (url == null || url.isBlank()) {
            throw new DatabaseRefusedException(DatabaseCode.DATABASE_POOL_ADDRESS_UNKNOWN, Map.of("pool", name));
        }
        DatabaseAddress.check(url);
        DatabaseTimeLimits.checkAddress(url);
        Properties driver = pool.getDataSourceProperties();
        DatabaseAddress.checkDriverProperties(driver.stringPropertyNames());
        String initSql = pool.getConnectionInitSql() == null ? "" : pool.getConnectionInitSql().toLowerCase(Locale.ROOT);
        for (String limit : LIMIT_NAMES) {
            if (initSql.contains(limit)) {
                throw new DatabaseRefusedException(DatabaseCode.DATABASE_TIME_LIMITS_REPLACED,
                        Map.of("setting", "the connection-init-sql of the pool " + name));
            }
        }
        for (Map.Entry<String, String> wanted : limits.driverProperties().entrySet()) {
            String given = given(driver, wanted.getKey());
            if (given == null) {
                set(pool, name, wanted);
            } else if (!given.equals(wanted.getValue())) {
                throw new DatabaseRefusedException(DatabaseCode.DATABASE_TIME_LIMITS_REPLACED,
                        Map.of("setting", "the driver property " + wanted.getKey() + " of the pool " + name));
            }
        }
        LOG.log(Level.INFO, "Database pool {0}: time limits {1}", name, limits);
    }

    /**
     * The pool's own value for a driver property, under the driver's exact name. The driver ignores any other
     * spelling, so one would leave the pool without the limit: it is refused.
     */
    private static String given(Properties driver, String property) {
        for (String key : driver.stringPropertyNames()) {
            if (!key.equals(property) && key.trim().equalsIgnoreCase(property)) {
                throw new DatabaseRefusedException(DatabaseCode.DATABASE_PARAMETER_MISSPELT,
                        Map.of("parameter", property));
            }
        }
        return driver.getProperty(property);
    }

    private static void set(HikariDataSource pool, String name, Map.Entry<String, String> property) {
        try {
            pool.addDataSourceProperty(property.getKey(), property.getValue());
        } catch (IllegalStateException sealed) {
            throw new DatabaseRefusedException(DatabaseCode.DATABASE_POOL_STARTED, Map.of("pool", name));
        }
    }

    /** The Hikari pool another DataSource wraps, or null when there is none or it cannot be reached. */
    private static HikariDataSource poolInside(DataSource ds) {
        try {
            return ds.isWrapperFor(HikariDataSource.class) ? ds.unwrap(HikariDataSource.class) : null;
        } catch (SQLException | RuntimeException e) {
            return null;
        }
    }
}
