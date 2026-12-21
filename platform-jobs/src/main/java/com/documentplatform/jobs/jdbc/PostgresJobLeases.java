package com.documentplatform.jobs.jdbc;

import com.documentplatform.jobs.JobLeases;
import com.documentplatform.jobs.JobState;
import com.documentplatform.jobs.Outcome;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * The lease rows in Postgres ({@code job_lease}): one short statement per claim, renew and finish, every time the
 * database's {@code now()}. Needs SELECT, INSERT, UPDATE on {@code job_lease} ({@link JobSchema#verify} checks it).
 */
public final class PostgresJobLeases implements JobLeases {

    public PostgresJobLeases(DataSource dataSource) {
        throw new UnsupportedOperationException("not built yet");
    }

    @Override
    public OptionalLong claim(String job, String holder, Duration lease) {
        throw new UnsupportedOperationException("not built yet");
    }

    @Override
    public boolean renew(String job, String holder, long fence, Duration lease) {
        throw new UnsupportedOperationException("not built yet");
    }

    @Override
    public boolean finish(String job, String holder, long fence, Outcome outcome, String code, Duration next) {
        throw new UnsupportedOperationException("not built yet");
    }

    @Override
    public void release(String job, String holder, long fence) {
        throw new UnsupportedOperationException("not built yet");
    }

    @Override
    public Optional<JobState> read(String job) {
        throw new UnsupportedOperationException("not built yet");
    }
}
