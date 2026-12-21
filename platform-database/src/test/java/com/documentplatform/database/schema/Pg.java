package com.documentplatform.database.schema;

import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One throwaway PostgreSQL for the test run; each test gets its own schema, made by the container's owner login. A
 * runtime login is made per test with exactly the rights the test grants.
 */
final class Pg {

    private static final PostgreSQLContainer CONTAINER = new PostgreSQLContainer("postgres:16-alpine");
    private static final AtomicInteger N = new AtomicInteger();

    static {
        CONTAINER.start();
        Runtime.getRuntime().addShutdownHook(new Thread(CONTAINER::stop));
    }

    final String schema = "sc" + N.incrementAndGet() + "_" + ProcessHandle.current().pid();
    final PGSimpleDataSource owner;

    Pg() {
        exec(admin(null), "create schema " + schema);
        owner = admin(schema);
    }

    /** Runs the statements as the schema's owner (the schema step). */
    Pg exec(String... sql) {
        exec(owner, sql);
        return this;
    }

    /** A login of its own, with USAGE on the schema and the given grants (written with the schema left out). */
    DataSource user(String... grants) {
        String user = schema + "_app";
        exec(admin(null), "create role " + user + " login password 'pw'", "grant usage on schema " + schema + " to " + user);
        for (String g : grants) {
            exec(admin(null), g.replace("{s}", schema).replace("{u}", user));
        }
        return login(user, "pw");
    }

    String userName() {
        return schema + "_app";
    }

    String host() {
        return CONTAINER.getHost();
    }

    int port() {
        return CONTAINER.getFirstMappedPort();
    }

    DataSource login(String user, String password) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(CONTAINER.getJdbcUrl());
        ds.setUser(user);
        ds.setPassword(password);
        ds.setCurrentSchema(schema);
        return ds;
    }

    static void exec(DataSource ds, String... sql) {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            for (String q : sql) {
                s.execute(q);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    private static PGSimpleDataSource admin(String schema) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(CONTAINER.getJdbcUrl());
        ds.setUser(CONTAINER.getUsername());
        ds.setPassword(CONTAINER.getPassword());
        if (schema != null) ds.setCurrentSchema(schema);
        return ds;
    }
}
