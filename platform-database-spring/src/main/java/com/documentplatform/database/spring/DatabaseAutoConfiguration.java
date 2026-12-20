package com.documentplatform.database.spring;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * The address rule and the time limits on every Hikari pool of the app ({@link DatabasePools}), from
 * {@code platform.database.*}. The limits are read and checked when the app starts, before any pool exists, so a wrong
 * one stops the start even in an app that has no pool yet.
 */
@AutoConfiguration
@ConditionalOnClass(HikariDataSource.class)
@EnableConfigurationProperties(DatabaseProperties.class)
public class DatabaseAutoConfiguration {

    /** Static, and bound from the environment itself: a post-processor is made before other beans. */
    @Bean
    static DatabasePools databasePools(Environment environment) {
        DatabaseProperties properties = Binder.get(environment)
                .bindOrCreate(DatabaseProperties.PREFIX, DatabaseProperties.class);
        return new DatabasePools(properties.limits());
    }
}
