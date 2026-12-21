package com.documentplatform.jobs.spring;

import com.documentplatform.jobs.jdbc.JobSchema;

import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One throwaway Postgres container for the test run; each test gets its own schema. {@link #migrated()} runs the SQL
 * files as the schema owner (the schema step); {@link #appUser} is the runtime login with only the rights granted.
 */
final class Pg {

    private static final PostgreSQLContainer CONTAINER = new PostgreSQLContainer("postgres:16-alpine");
    private static final AtomicInteger N = new AtomicInteger();

    static {
        CONTAINER.start();
        Runtime.getRuntime().addShutdownHook(new Thread(CONTAINER::stop));
    }

    final String schema = "jobsp" + N.incrementAndGet() + "_" + ProcessHandle.current().pid();
    final PGSimpleDataSource owner;

    private Pg() {
        exec(admin(null), "create schema " + schema);
        owner = admin(schema);
    }

    static Pg empty() {
        return new Pg();
    }

    static Pg migrated() {
        Pg db = new Pg();
        for (String script : JobSchema.scripts()) {
            db.exec(JobSchema.script(script));
        }
        return db;
    }

    void exec(String... sql) {
        exec(owner, sql);
    }

    /** A login with {@code rights} on job_lease and SELECT on the version table; password "pw". */
    DataSource appUser(String rights) {
        String user = schema + "_app";
        exec(admin(null), "create role " + user + " login password 'pw'",
                "grant usage on schema " + schema + " to " + user,
                "grant " + rights + " on " + schema + ".job_lease to " + user,
                "grant select on " + schema + "." + JobSchema.VERSION_TABLE + " to " + user);
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(CONTAINER.getJdbcUrl());
        ds.setUser(user);
        ds.setPassword("pw");
        ds.setCurrentSchema(schema);
        return ds;
    }

    static void exec(DataSource ds, String... sql) {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            for (String q : sql) {
                s.execute(q);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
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
