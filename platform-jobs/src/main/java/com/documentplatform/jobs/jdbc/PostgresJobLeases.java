package com.documentplatform.jobs.jdbc;

import com.documentplatform.jobs.JobCode;
import com.documentplatform.jobs.JobException;
import com.documentplatform.jobs.JobLeases;
import com.documentplatform.jobs.JobState;
import com.documentplatform.jobs.Outcome;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * The lease rows in Postgres ({@code job_lease}): one short statement per claim, renew and finish, every time the
 * database's {@code now()}. Needs SELECT, INSERT, UPDATE on {@code job_lease} ({@link JobSchema#verify} checks it).
 * A failure is {@link JobCode#JOB_STORE_FAILED} with the SQL state only, never the address, user or statement.
 */
public final class PostgresJobLeases implements JobLeases {

    private static final String MAKE = "insert into job_lease (name, next_due) values (?, now()) on conflict do nothing";
    private static final String CLAIM = "update job_lease set holder = ?, fence = fence + 1,"
            + " lease_until = now() + ? * interval '1 millisecond', last_started = now()"
            + " where name = ? and next_due <= now() and (holder is null or lease_until < now()) returning fence";
    private static final String RENEW = "update job_lease set lease_until = now() + ? * interval '1 millisecond'"
            + " where name = ? and holder = ? and fence = ?";
    private static final String FINISH = "update job_lease set holder = null, lease_until = null,"
            + " last_finished = now(), last_outcome = ?, last_code = ?,"
            + " next_due = case when ?::bigint is null then next_due"
            + " else last_started + ?::bigint * interval '1 millisecond' end"
            + " where name = ? and holder = ? and fence = ?";
    private static final String RELEASE = "update job_lease set holder = null, lease_until = null"
            + " where name = ? and holder = ? and fence = ?";
    private static final String READ = "select holder, fence, lease_until, next_due, last_started, last_finished,"
            + " last_outcome, last_code, now() from job_lease where name = ?";

    private final DataSource dataSource;

    public PostgresJobLeases(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    @Override
    public OptionalLong claim(String job, String holder, Duration lease) {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(true);
            try (PreparedStatement ps = c.prepareStatement(MAKE)) {
                ps.setString(1, job);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(CLAIM)) {
                ps.setString(1, holder);
                ps.setLong(2, lease.toMillis());
                ps.setString(3, job);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? OptionalLong.of(rs.getLong(1)) : OptionalLong.empty();
                }
            }
        } catch (SQLException e) {
            throw failed("claimed", e);
        }
    }

    @Override
    public boolean renew(String job, String holder, long fence, Duration lease) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(RENEW)) {
            c.setAutoCommit(true);
            ps.setLong(1, lease.toMillis());
            ps.setString(2, job);
            ps.setString(3, holder);
            ps.setLong(4, fence);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw failed("renewed", e);
        }
    }

    @Override
    public boolean finish(String job, String holder, long fence, Outcome outcome, String code, Duration next) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(FINISH)) {
            c.setAutoCommit(true);
            ps.setString(1, outcome.name());
            ps.setString(2, code);
            if (next == null) {
                ps.setNull(3, Types.BIGINT);
                ps.setNull(4, Types.BIGINT);
            } else {
                ps.setLong(3, next.toMillis());
                ps.setLong(4, next.toMillis());
            }
            ps.setString(5, job);
            ps.setString(6, holder);
            ps.setLong(7, fence);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw failed("finished", e);
        }
    }

    @Override
    public void release(String job, String holder, long fence) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(RELEASE)) {
            c.setAutoCommit(true);
            ps.setString(1, job);
            ps.setString(2, holder);
            ps.setLong(3, fence);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw failed("released", e);
        }
    }

    @Override
    public Optional<JobState> read(String job) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(READ)) {
            ps.setString(1, job);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                String outcome = rs.getString(7);
                return Optional.of(new JobState(job, rs.getString(1), rs.getLong(2), at(rs.getTimestamp(3)),
                        at(rs.getTimestamp(4)), at(rs.getTimestamp(5)), at(rs.getTimestamp(6)),
                        outcome == null ? null : Outcome.valueOf(outcome), rs.getString(8), at(rs.getTimestamp(9))));
            }
        } catch (SQLException e) {
            throw failed("read", e);
        }
    }

    private static Instant at(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static JobException failed(String what, SQLException e) {
        return new JobException(JobCode.JOB_STORE_FAILED, "the job lease could not be " + what + " (SQL state "
                + e.getSQLState() + ")");
    }
}
