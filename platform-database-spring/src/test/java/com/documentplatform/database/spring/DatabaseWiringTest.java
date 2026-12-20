package com.documentplatform.database.spring;

import com.documentplatform.database.DatabaseCode;
import com.documentplatform.database.DatabaseRefusedException;
import com.documentplatform.errors.HasPlatformCode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

import javax.sql.DataSource;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The wiring with Spring Boot's own pool. A Hikari pool opens no connection until it is used, so no database is needed:
 * what is checked is what each pool would connect with.
 */
class DatabaseWiringTest {

    private static final String LOCAL = "jdbc:postgresql://localhost:5432/app";

    private final ApplicationContextRunner run = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(DatabaseAutoConfiguration.class, DataSourceAutoConfiguration.class))
            .withPropertyValues("spring.datasource.url=" + LOCAL, "spring.datasource.username=app",
                    "spring.datasource.password=made-up-for-tests");

    private static Properties driver(DataSource ds) {
        return ((HikariDataSource) ds).getDataSourceProperties();
    }

    private static DatabaseCode code(Throwable startFailure) {
        for (Throwable t = startFailure; t != null; t = t.getCause()) {
            if (t instanceof HasPlatformCode h) return (DatabaseCode) h.platformCode();
        }
        throw new AssertionError("no code in " + startFailure);
    }

    @Test
    void springBootsPoolCarriesThePlatformsLimits() {
        run.run(ctx -> {
            assertThat(ctx).hasNotFailed();
            Properties driver = driver(ctx.getBean(DataSource.class));
            assertThat(driver.getProperty("options"))
                    .isEqualTo("-c statement_timeout=120s -c idle_in_transaction_session_timeout=600s");
            assertThat(driver.getProperty("socketTimeout")).isEqualTo("150");
        });
    }

    @Test
    void anAppMayCutSoonerAndABareNumberIsSeconds() {
        run.withPropertyValues("platform.database.statement-timeout=30", "platform.database.idle-in-transaction-timeout=1m",
                "platform.database.socket-timeout=45s").run(ctx -> {
            Properties driver = driver(ctx.getBean(DataSource.class));
            assertThat(driver.getProperty("options"))
                    .isEqualTo("-c statement_timeout=30s -c idle_in_transaction_session_timeout=60s");
            assertThat(driver.getProperty("socketTimeout")).isEqualTo("45");
        });
    }

    @Test
    void aLongerLimitStopsTheStartEvenWithoutAPool() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(DatabaseAutoConfiguration.class))
                .withPropertyValues("platform.database.statement-timeout=10m").run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(code(ctx.getStartupFailure())).isEqualTo(DatabaseCode.DATABASE_TIME_LIMIT_INVALID);
                });
        run.withPropertyValues("platform.database.socket-timeout=100s").run(ctx ->
                assertThat(code(ctx.getStartupFailure())).isEqualTo(DatabaseCode.DATABASE_TIME_LIMITS_OUT_OF_ORDER));
    }

    @Test
    void aRemoteDatabaseWithoutVerifiedTlsStopsTheStart() {
        run.withPropertyValues("spring.datasource.url=jdbc:postgresql://db.elsewhere.example/app").run(ctx ->
                assertThat(code(ctx.getStartupFailure())).isEqualTo(DatabaseCode.DATABASE_TLS_REQUIRED));
        run.withPropertyValues("spring.datasource.url=jdbc:postgresql://localhost/app?PGHOST=db.elsewhere.example")
                .run(ctx -> assertThat(code(ctx.getStartupFailure()))
                        .isEqualTo(DatabaseCode.DATABASE_HOST_IN_PARAMETERS));
        run.withPropertyValues("spring.datasource.url=jdbc:postgresql://db.elsewhere.example/app?sslmode=verify-full")
                .run(ctx -> assertThat(ctx).hasNotFailed());
    }

    @Test
    void aPoolSettingThatWeakensTheServerCheckStopsTheStart() {
        run.withPropertyValues("spring.datasource.url=jdbc:postgresql://db.elsewhere.example/app?sslmode=verify-full",
                "spring.datasource.hikari.data-source-properties.sslfactory=org.postgresql.ssl.NonValidatingFactory")
                .run(ctx -> assertThat(code(ctx.getStartupFailure()))
                        .isEqualTo(DatabaseCode.DATABASE_SERVER_CHECK_REPLACED));
        run.withPropertyValues("spring.datasource.url=jdbc:postgresql:app",
                "spring.datasource.hikari.data-source-properties.PGHOST=db.elsewhere.example")
                .run(ctx -> assertThat(code(ctx.getStartupFailure()))
                        .isEqualTo(DatabaseCode.DATABASE_HOST_IN_PARAMETERS));
    }

    @Test
    void aPoolSettingOrAnAddressThatReplacesTheLimitsStopsTheStart() {
        run.withPropertyValues("spring.datasource.hikari.data-source-properties.options=-c search_path=app")
                .run(ctx -> assertThat(code(ctx.getStartupFailure()))
                        .isEqualTo(DatabaseCode.DATABASE_TIME_LIMITS_REPLACED));
        run.withPropertyValues("spring.datasource.hikari.data-source-properties.socketTimeout=0")
                .run(ctx -> assertThat(code(ctx.getStartupFailure()))
                        .isEqualTo(DatabaseCode.DATABASE_TIME_LIMITS_REPLACED));
        run.withPropertyValues("spring.datasource.hikari.connection-init-sql=SET statement_timeout = 0")
                .run(ctx -> assertThat(code(ctx.getStartupFailure()))
                        .isEqualTo(DatabaseCode.DATABASE_TIME_LIMITS_REPLACED));
        run.withPropertyValues("spring.datasource.url=" + LOCAL + "?socketTimeout=0")
                .run(ctx -> assertThat(code(ctx.getStartupFailure()))
                        .isEqualTo(DatabaseCode.DATABASE_TIME_LIMITS_REPLACED));
    }

    @Test
    void aPoolSettingThatSaysTheSameAsTheLimitsIsAccepted() {
        run.withPropertyValues("spring.datasource.hikari.data-source-properties.socketTimeout=150",
                "spring.datasource.hikari.connection-init-sql=SET application_name = 'app'")
                .run(ctx -> assertThat(ctx).hasNotFailed());
    }

    @Test
    void theAppsOwnPoolCarriesTheLimitsToo() {
        run.withUserConfiguration(OwnPool.class).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            Properties driver = driver(ctx.getBean("ownPool", DataSource.class));
            assertThat(driver.getProperty("socketTimeout")).isEqualTo("150");
        });
    }

    @Test
    void aPoolAlreadyRunningCannotBeGivenItsLimitsAndStopsTheStart() {
        run.withUserConfiguration(StartedPool.class).run(ctx ->
                assertThat(code(ctx.getStartupFailure())).isEqualTo(DatabaseCode.DATABASE_POOL_STARTED));
    }

    @Test
    void aDataSourceOfAnotherKindIsLeftAsItIs() {
        run.withUserConfiguration(OtherKind.class).run(ctx -> assertThat(ctx).hasNotFailed());
    }

    @Test
    void theStartFailureSaysTheCodeAndWhatToDoButNeverTheAddress() {
        run.withPropertyValues("spring.datasource.url=jdbc:postgresql://secret-host.internal/app").run(ctx -> {
            FailureAnalysis analysis = new DatabaseFailureAnalyzer().analyze(ctx.getStartupFailure());
            assertThat(analysis).isNotNull();
            assertThat(analysis.getDescription()).startsWith("DATABASE_TLS_REQUIRED: ").contains("sslmode=verify-full")
                    .doesNotContain("secret-host");
            assertThat(analysis.getAction()).contains("docs/install/database.md");
            assertThat(ctx.getStartupFailure()).hasRootCauseInstanceOf(DatabaseRefusedException.class);
        });
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnPool {
        @Bean
        HikariDataSource ownPool() {
            HikariDataSource pool = new HikariDataSource();
            pool.setJdbcUrl("jdbc:postgresql://127.0.0.1/other");
            return pool;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class StartedPool {
        @Bean(destroyMethod = "close")
        HikariDataSource startedPool() {
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl("jdbc:postgresql://127.0.0.1:1/other");
            config.setInitializationFailTimeout(-1);
            return new HikariDataSource(config);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class OtherKind {
        @Bean
        DataSource otherKind() {
            return new SimpleDriverDataSource();
        }
    }
}
