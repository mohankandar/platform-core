package com.documentplatform.jobs;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Runs the app's jobs, each on its own daemon thread {@code platform-job-<name>}, so a slow job never delays another.
 *
 * <p>Each run: the work gate (the job's conditions; closed is a skip, not a failure), the lease for a one-instance job
 * (claimed only when due and free; renewed every third of the lease on the runner's own thread while the job runs;
 * finished with the outcome, the job next due one interval after the run's start), then the job. A failure is logged
 * once with its code and reference (never the exception's text), and again when the job works. First run: the shorter
 * of the interval and one minute after {@link #start()}, plus up to 10 % so instances started together do not all try
 * at once. A one-instance job is tried at that pace (at most every minute) and runs when its lease row says it is due.
 *
 * <p>{@link #stop()}: no new runs; a running job is interrupted after the stop grace and its lease freed, the job
 * staying due for another instance.
 */
public final class JobRunner implements AutoCloseable {

    /**
     * @param instanceId this instance's name in the lease rows ({@code [A-Za-z0-9._:-]{1,128}}, never secret)
     * @param lease      how long a claim holds before another instance may take it over (1 second to 1 hour)
     * @param stopGrace  how long a running job may finish after {@link #stop()} (0 to 10 minutes)
     */
    public record Settings(String instanceId, Duration lease, Duration stopGrace) {

        public Settings {
            Objects.requireNonNull(instanceId, "instanceId");
            Objects.requireNonNull(lease, "lease");
            Objects.requireNonNull(stopGrace, "stopGrace");
        }

        /** A lease of 5 minutes and a stop grace of 10 seconds. */
        public static Settings of(String instanceId) {
            return new Settings(instanceId, Duration.ofMinutes(5), Duration.ofSeconds(10));
        }
    }

    /** Told after every run, for meters: the job, how it ended and how long it took (zero for a skip). */
    @FunctionalInterface
    public interface RunListener {
        void ran(String job, Outcome outcome, Duration took);
    }

    /**
     * @param leases the lease store; may be null when no job is {@link Job.Scope#ONE_INSTANCE}
     * @throws JobException {@link JobCode#JOB_NAME_INVALID} for a job name not of its form or used twice;
     *                      {@link JobCode#JOB_SETTINGS_INVALID} for an interval, lease, grace or instance ID out of
     *                      bounds, or a one-instance job without a lease store; every problem listed
     */
    public JobRunner(List<? extends Job> jobs, JobLeases leases, WorkGate gate, Settings settings, Clock clock) {
        throw new UnsupportedOperationException("not built yet");
    }

    /** Starts the timers. */
    public synchronized void start() {
        throw new UnsupportedOperationException("not built yet");
    }

    /** Stops the timers and waits for running jobs (see the class note). */
    public void stop() {
        throw new UnsupportedOperationException("not built yet");
    }

    @Override
    public void close() {
        stop();
    }

    /** The jobs, in the order given. */
    public List<Job> jobs() {
        throw new UnsupportedOperationException("not built yet");
    }

    /** Adds a listener told after every run. */
    public void onRun(RunListener listener) {
        throw new UnsupportedOperationException("not built yet");
    }

    /**
     * What is known of the job: its lease row for a one-instance job, this instance's runs otherwise; empty before the
     * first run.
     *
     * @throws JobException {@link JobCode#JOB_STORE_FAILED} when the lease row cannot be read
     */
    public Optional<JobState> state(String job) {
        throw new UnsupportedOperationException("not built yet");
    }

    /** The job's interval, for the checks. */
    public Duration every(String job) {
        throw new UnsupportedOperationException("not built yet");
    }

    /** One attempt of the named job now, on the caller's thread (the timer's body). */
    void cycle(String job) {
        throw new UnsupportedOperationException("not built yet");
    }
}
