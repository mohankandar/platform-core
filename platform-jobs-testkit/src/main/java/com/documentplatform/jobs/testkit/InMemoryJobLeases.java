package com.documentplatform.jobs.testkit;

import com.documentplatform.jobs.JobCode;
import com.documentplatform.jobs.JobException;
import com.documentplatform.jobs.JobLeases;
import com.documentplatform.jobs.JobState;
import com.documentplatform.jobs.Outcome;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * The lease rows in memory, with the same rules as the Postgres store. Its time is its own: real time from
 * {@link #InMemoryJobLeases()}, or a time the test moves ({@link #at}, {@link #advance}). {@link #down} makes every call
 * fail with {@link JobCode#JOB_STORE_FAILED}; {@link #expire} ends a lease now.
 */
public final class InMemoryJobLeases implements JobLeases {

    private final Map<String, Row> rows = new HashMap<>();
    private Instant fixed;
    private boolean down;

    /** Real time. */
    public InMemoryJobLeases() {
    }

    /** A time the test moves, starting at {@code start}. */
    public static InMemoryJobLeases at(Instant start) {
        InMemoryJobLeases l = new InMemoryJobLeases();
        l.fixed = start;
        return l;
    }

    /** Moves the store's time on (only for a store made with {@link #at}). */
    public synchronized void advance(Duration by) {
        if (fixed == null) throw new IllegalStateException("this store runs on real time");
        fixed = fixed.plus(by);
    }

    public synchronized Instant now() {
        return fixed != null ? fixed : Instant.now();
    }

    /** Every call fails while down. */
    public synchronized void down(boolean down) {
        this.down = down;
    }

    /** Ends the job's lease now, as if its holder had stopped renewing it long ago. */
    public synchronized void expire(String job) {
        Row r = rows.get(job);
        if (r != null && r.holder != null) r.leaseUntil = now().minusMillis(1);
    }

    @Override
    public synchronized OptionalLong claim(String job, String holder, Duration lease) {
        up();
        Instant now = now();
        Row r = rows.computeIfAbsent(job, k -> new Row(now));
        if (r.nextDue.isAfter(now)) return OptionalLong.empty();
        if (r.holder != null && !r.leaseUntil.isBefore(now)) return OptionalLong.empty();
        r.holder = holder;
        r.fence++;
        r.leaseUntil = now.plus(lease);
        r.lastStarted = now;
        return OptionalLong.of(r.fence);
    }

    @Override
    public synchronized boolean renew(String job, String holder, long fence, Duration lease) {
        up();
        Row r = held(job, holder, fence);
        if (r == null) return false;
        r.leaseUntil = now().plus(lease);
        return true;
    }

    @Override
    public synchronized boolean finish(String job, String holder, long fence, Outcome outcome, String code,
                                       Duration next) {
        up();
        Row r = held(job, holder, fence);
        if (r == null) return false;
        r.holder = null;
        r.leaseUntil = null;
        r.lastFinished = now();
        r.lastOutcome = outcome;
        r.lastCode = code;
        if (next != null) r.nextDue = r.lastStarted.plus(next);
        return true;
    }

    @Override
    public synchronized void release(String job, String holder, long fence) {
        up();
        Row r = held(job, holder, fence);
        if (r == null) return;
        r.holder = null;
        r.leaseUntil = null;
    }

    @Override
    public synchronized Optional<JobState> read(String job) {
        up();
        Row r = rows.get(job);
        if (r == null) return Optional.empty();
        return Optional.of(new JobState(job, r.holder, r.fence, r.leaseUntil, r.nextDue, r.lastStarted,
                r.lastFinished, r.lastOutcome, r.lastCode, now()));
    }

    private Row held(String job, String holder, long fence) {
        Row r = rows.get(job);
        return r != null && holder.equals(r.holder) && r.fence == fence ? r : null;
    }

    private void up() {
        if (down) throw new JobException(JobCode.JOB_STORE_FAILED, "the in-memory lease store is down");
    }

    private static final class Row {
        String holder;
        long fence;
        Instant leaseUntil;
        Instant nextDue;
        Instant lastStarted;
        Instant lastFinished;
        Outcome lastOutcome;
        String lastCode;

        Row(Instant now) {
            nextDue = now;
        }
    }
}
