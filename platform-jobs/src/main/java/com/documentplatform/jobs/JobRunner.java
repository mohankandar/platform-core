package com.documentplatform.jobs;

import com.documentplatform.errors.FailureLog;
import com.documentplatform.errors.HasPlatformCode;
import com.documentplatform.errors.PlatformCode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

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
 * <p>{@link #stop()}: no new runs; a running job is interrupted after the stop grace. A job that then ends frees its
 * lease, staying due for another instance; a job that ignores the interrupt keeps running and keeps its lease, no
 * longer renewed, until the lease runs out, so it never runs on two instances at once. An exception or error from a
 * job is a failure; the job's timer always goes on.
 */
public final class JobRunner implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(JobRunner.class.getName());
    private static final Pattern INSTANCE = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    private static final Duration LEAST_EVERY = Duration.ofSeconds(1);
    private static final Duration MOST_EVERY = Duration.ofDays(7);
    private static final Duration LONGEST_TRY = Duration.ofMinutes(1);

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

    private final Map<String, Slot> slots;
    private final List<Job> jobs;
    private final JobLeases leases;
    private final Settings settings;
    private final Clock clock;
    private final List<RunListener> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, Active> active = new ConcurrentHashMap<>();
    private final ScheduledThreadPoolExecutor renewer;
    private ScheduledExecutorService pool;
    private volatile boolean stopping;
    private volatile boolean graceOver;

    /**
     * @param leases the lease store; may be null when no job is {@link Job.Scope#ONE_INSTANCE}
     * @throws JobException {@link JobCode#JOB_NAME_INVALID} for a job name not of its form or used twice;
     *                      {@link JobCode#JOB_SETTINGS_INVALID} for an interval, lease, grace or instance ID out of
     *                      bounds, or a one-instance job without a lease store; every problem listed
     */
    public JobRunner(List<? extends Job> jobs, JobLeases leases, WorkGate gate, Settings settings, Clock clock) {
        Objects.requireNonNull(jobs, "jobs");
        Objects.requireNonNull(gate, "gate");
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(clock, "clock");
        Map<String, Slot> byName = new LinkedHashMap<>();
        for (Job job : jobs) {
            String name = job.name();
            if (name == null || !CachingGate.NAME.matcher(name).matches()) {
                throw new JobException(JobCode.JOB_NAME_INVALID, "a job is named \"" + CachingGate.safe(name)
                        + "\"; a name is 1 to 64 lower-case letters, digits, dots and dashes");
            }
            if (byName.containsKey(name)) {
                throw new JobException(JobCode.JOB_NAME_INVALID, "two jobs are named " + name);
            }
            Set<String> gatedBy = job.gatedBy() == null ? WorkGate.ALL : job.gatedBy();
            byName.put(name, new Slot(job, gate.only(gatedBy)));
            if (!gatedBy.equals(WorkGate.ALL)) {
                List<String> unknown = gatedBy.stream().filter(n -> !gate.conditions().contains(n))
                        .map(CachingGate::safe).sorted().toList();
                if (!unknown.isEmpty()) {
                    LOG.log(System.Logger.Level.INFO, "Job {0} names the gate conditions {1}, which this app does not "
                            + "have; they do not pause it", name, String.join(", ", unknown));
                }
            }
        }
        List<String> problems = new ArrayList<>();
        List<String> needLeases = new ArrayList<>();
        for (Slot s : byName.values()) {
            Duration every = s.job.every();
            if (every == null || every.compareTo(LEAST_EVERY) < 0 || every.compareTo(MOST_EVERY) > 0) {
                problems.add("job " + s.name + ": its interval must be 1 second to 7 days");
            }
            if (s.job.scope() == Job.Scope.ONE_INSTANCE) needLeases.add(s.name);
        }
        if (!INSTANCE.matcher(settings.instanceId()).matches()) {
            problems.add("the instance ID must be 1 to 128 letters, digits, dots, colons, underscores and dashes");
        }
        if (settings.lease().compareTo(Duration.ofSeconds(1)) < 0 || settings.lease().compareTo(Duration.ofHours(1)) > 0) {
            problems.add("the lease must be 1 second to 1 hour");
        }
        if (settings.stopGrace().isNegative() || settings.stopGrace().compareTo(Duration.ofMinutes(10)) > 0) {
            problems.add("the stop grace must be 0 to 10 minutes");
        }
        if (leases == null && !needLeases.isEmpty()) {
            problems.add("a lease store is needed for the one-instance jobs " + String.join(", ", needLeases));
        }
        if (!problems.isEmpty()) {
            throw new JobException(JobCode.JOB_SETTINGS_INVALID, String.join("; ", problems));
        }
        this.slots = byName;
        this.jobs = byName.values().stream().map(s -> s.job).toList();
        this.leases = leases;
        this.settings = settings;
        this.clock = clock;
        this.renewer = new ScheduledThreadPoolExecutor(1, daemons("platform-job-leases"));
        this.renewer.setKeepAliveTime(1, TimeUnit.MINUTES);
        this.renewer.allowCoreThreadTimeOut(true);
        this.renewer.setRemoveOnCancelPolicy(true);
    }

    /** Starts the timers. */
    public synchronized void start() {
        if (pool != null) return;
        stopping = false;
        graceOver = false;
        ScheduledThreadPoolExecutor p = new ScheduledThreadPoolExecutor(Math.max(1, slots.size()),
                daemons("platform-job"));
        p.setRemoveOnCancelPolicy(true);
        for (Slot s : slots.values()) {
            Duration every = s.job.every();
            Duration first = every.compareTo(LONGEST_TRY) < 0 ? every : LONGEST_TRY;
            long jitter = ThreadLocalRandom.current().nextLong(first.toMillis() / 10 + 1);
            Duration tick = s.job.scope() == Job.Scope.ONE_INSTANCE && every.compareTo(LONGEST_TRY) > 0
                    ? LONGEST_TRY : every;
            p.scheduleWithFixedDelay(() -> timed(s.name), first.toMillis() + jitter, tick.toMillis(),
                    TimeUnit.MILLISECONDS);
        }
        pool = p;
    }

    /** Stops the timers and waits for running jobs (see the class note). */
    public void stop() {
        ScheduledExecutorService p;
        synchronized (this) {
            stopping = true;
            p = pool;
            pool = null;
        }
        if (p != null) {
            p.shutdown();
            try {
                if (!p.awaitTermination(settings.stopGrace().toMillis(), TimeUnit.MILLISECONDS)) {
                    p.shutdownNow();
                    p.awaitTermination(2, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                p.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        graceOver = true;
        for (String job : active.keySet()) {
            LOG.log(System.Logger.Level.WARNING, "Job {0} did not end when it was stopped; its lease is no longer "
                    + "renewed and is left to run out, so no other instance runs it meanwhile", job);
        }
    }

    @Override
    public void close() {
        stop();
    }

    /** The jobs, in the order given. */
    public List<Job> jobs() {
        return jobs;
    }

    /** Adds a listener told after every run. */
    public void onRun(RunListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /**
     * What is known of the job: its lease row for a one-instance job, this instance's runs otherwise; empty before the
     * first run.
     *
     * @throws JobException {@link JobCode#JOB_STORE_FAILED} when the lease row cannot be read
     */
    public Optional<JobState> state(String job) {
        Slot s = slot(job);
        if (s.job.scope() == Job.Scope.ONE_INSTANCE) return leases.read(job);
        JobState l = s.local;
        if (l == null) return Optional.empty();
        return Optional.of(new JobState(l.job(), l.holder(), 0, null, l.nextDue(), l.lastStarted(), l.lastFinished(),
                l.lastOutcome(), l.lastCode(), clock.instant()));
    }

    /** The job's interval, for the checks. */
    public Duration every(String job) {
        return slot(job).job.every();
    }

    /** The timer's body: one attempt, never letting a failure end the timer. */
    private void timed(String name) {
        Thread t = Thread.currentThread();
        String before = t.getName();
        t.setName("platform-job-" + name);
        try {
            cycle(name);
        } catch (Throwable e) {
            try {
                LOG.log(System.Logger.Level.WARNING, "{0}: job {1} could not be run ({2})", JobCode.JOB_FAILED, name,
                        HasPlatformCode.codeOf(e).map(PlatformCode::name).orElse("no code"));
            } catch (Throwable ignored) {
                // the timer goes on even when the log cannot be written (out of memory)
            }
        } finally {
            t.setName(before);
        }
    }

    /** One attempt of the named job now, on the caller's thread (the timer's body). */
    void cycle(String job) {
        Slot s = slot(job);
        if (stopping || Thread.currentThread().isInterrupted()) return;
        if (s.job.scope() == Job.Scope.ONE_INSTANCE) {
            cycleOnce(s);
        } else {
            cycleHere(s);
        }
    }

    private void cycleOnce(Slot s) {
        OptionalLong claimed;
        try {
            claimed = leases.claim(s.name, settings.instanceId(), settings.lease());
            s.storeWorks();
        } catch (RuntimeException e) {
            s.storeFailed();
            return;
        }
        if (claimed.isEmpty()) return;
        long fence = claimed.getAsLong();
        WorkGate.Decision d = s.gate.check();
        if (!d.open()) {
            finish(s, fence, Outcome.SKIPPED_GATE, codeName(d.code()), null);
            tell(s.name, Outcome.SKIPPED_GATE, Duration.ZERO);
            return;
        }
        Active a = new Active(fence, settings.lease());
        active.put(s.name, a);
        long period = Math.max(100, settings.lease().toMillis() / 3);
        ScheduledFuture<?> renewing = renewer.scheduleAtFixedRate(() -> renew(s, a), period, period,
                TimeUnit.MILLISECONDS);
        long started = System.nanoTime();
        Result r;
        try {
            r = run(s, fence, () -> a.holds() && !stopping);
        } finally {
            renewing.cancel(false);
            active.remove(s.name, a);
        }
        Duration took = Duration.ofNanos(System.nanoTime() - started);
        if (r.cutOff) {
            release(s.name, a);
            return;
        }
        boolean lost = !a.holds();
        if (lost) s.leaseLost();
        Written written = finish(s, fence, lost ? Outcome.LEASE_LOST : r.outcome, lost ? null : r.code,
                s.job.every());
        if (written == Written.REFUSED && !lost) s.leaseLost();
        Outcome outcome = lost || written == Written.REFUSED ? Outcome.LEASE_LOST
                : written == Written.FAILED ? Outcome.STORE_FAILED : r.outcome;
        report(s, outcome, r.code);
        tell(s.name, outcome, took);
    }

    private void cycleHere(Slot s) {
        Instant now = clock.instant();
        WorkGate.Decision d = s.gate.check();
        if (!d.open()) {
            JobState l = s.local;
            s.local = new JobState(s.name, null, 0, null, now, l == null ? null : l.lastStarted(),
                    l == null ? null : l.lastFinished(), Outcome.SKIPPED_GATE, codeName(d.code()), now);
            tell(s.name, Outcome.SKIPPED_GATE, Duration.ZERO);
            return;
        }
        JobState l = s.local;
        s.local = new JobState(s.name, settings.instanceId(), 0, null, now, now,
                l == null ? null : l.lastFinished(), l == null ? null : l.lastOutcome(),
                l == null ? null : l.lastCode(), now);
        long started = System.nanoTime();
        Result r = run(s, 0, () -> !stopping);
        if (r.cutOff) {
            s.local = l;
            return;
        }
        Instant end = clock.instant();
        s.local = new JobState(s.name, null, 0, null, now.plus(s.job.every()), now, end, r.outcome, r.code, end);
        report(s, r.outcome, r.code);
        tell(s.name, r.outcome, Duration.ofNanos(System.nanoTime() - started));
    }

    private Result run(Slot s, long fence, BooleanSupplier held) {
        JobContext context = new JobContext(s.name, fence, s.gate, held);
        try {
            s.job.run(context);
            return new Result(Outcome.OK, null, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(Outcome.FAILED, null, true);
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Exception | Error e) {
            if (stopping) return new Result(Outcome.FAILED, null, true);
            String code = HasPlatformCode.codeOf(e).map(PlatformCode::name).orElse(JobCode.JOB_FAILED.name());
            return new Result(Outcome.FAILED, code, false);
        }
    }

    private void renew(Slot s, Active a) {
        if (a.lost || graceOver) return;
        try {
            if (leases.renew(s.name, settings.instanceId(), a.fence, settings.lease())) {
                a.renewedAt = System.nanoTime();
            } else {
                a.lost = true;
            }
        } catch (RuntimeException e) {
            s.storeFailed();
        }
    }

    private Written finish(Slot s, long fence, Outcome outcome, String code, Duration next) {
        try {
            boolean done = leases.finish(s.name, settings.instanceId(), fence, outcome, code, next);
            s.storeWorks();
            return done ? Written.YES : Written.REFUSED;
        } catch (RuntimeException e) {
            s.storeFailed();
            return Written.FAILED;
        }
    }

    /** Whether a run's outcome was recorded: yes, refused (the lease was taken over), or the store failed. */
    private enum Written { YES, REFUSED, FAILED }

    private void release(String name, Active a) {
        try {
            leases.release(name, settings.instanceId(), a.fence);
        } catch (RuntimeException e) {
            Slot s = slots.get(name);
            if (s != null) s.storeFailed();
        }
    }

    private void report(Slot s, Outcome outcome, String code) {
        if (outcome == Outcome.FAILED) {
            s.failed(code);
        } else if (outcome == Outcome.OK) {
            s.works();
        }
    }

    private void tell(String name, Outcome outcome, Duration took) {
        for (RunListener l : listeners) {
            try {
                l.ran(name, outcome, took);
            } catch (RuntimeException e) {
                // a listener's failure never stops a job
            }
        }
    }

    private Slot slot(String job) {
        Slot s = slots.get(job);
        if (s == null) throw new IllegalArgumentException("No job of that name");
        return s;
    }

    private static String codeName(PlatformCode code) {
        return code == null ? null : code.name();
    }

    private static ThreadFactory daemons(String prefix) {
        AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    private record Result(Outcome outcome, String code, boolean cutOff) {
    }

    /** A run holding its lease: lost once a renewal is refused or none succeeded within the lease. */
    private static final class Active {
        final long fence;
        final long leaseNanos;
        volatile long renewedAt = System.nanoTime();
        volatile boolean lost;

        Active(long fence, Duration lease) {
            this.fence = fence;
            this.leaseNanos = lease.toNanos();
        }

        boolean holds() {
            return !lost && System.nanoTime() - renewedAt < leaseNanos;
        }
    }

    /** One job with its gate, this instance's state and what was logged about it. */
    private static final class Slot {
        final Job job;
        final String name;
        final WorkGate gate;
        volatile JobState local;
        private boolean failing;
        private boolean storeFailing;

        Slot(Job job, WorkGate gate) {
            this.job = job;
            this.name = job.name();
            this.gate = gate;
        }

        synchronized void failed(String code) {
            if (failing) return;
            failing = true;
            String reference = FailureLog.record(JobCode.JOB_FAILED, Map.of("job", name, "reason", code));
            LOG.log(System.Logger.Level.WARNING, "{0}: job {1} failed ({2}), reference {3}", JobCode.JOB_FAILED,
                    name, code, reference);
        }

        synchronized void works() {
            if (!failing) return;
            failing = false;
            LOG.log(System.Logger.Level.INFO, "Job {0} works again", name);
        }

        synchronized void leaseLost() {
            LOG.log(System.Logger.Level.WARNING, "{0}: job {1} lost its lease while it ran; it was not recorded",
                    JobCode.JOB_LEASE_LOST, name);
        }

        synchronized void storeFailed() {
            if (storeFailing) return;
            storeFailing = true;
            LOG.log(System.Logger.Level.WARNING, "{0}: job {1} could not reach its lease record; it waits",
                    JobCode.JOB_STORE_FAILED, name);
        }

        synchronized void storeWorks() {
            if (!storeFailing) return;
            storeFailing = false;
            LOG.log(System.Logger.Level.INFO, "Job {0} reaches its lease record again", name);
        }
    }
}
