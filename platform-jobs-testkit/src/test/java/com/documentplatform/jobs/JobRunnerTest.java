package com.documentplatform.jobs;

import com.documentplatform.jobs.testkit.InMemoryJobLeases;
import com.documentplatform.jobs.testkit.ManualGate;
import com.documentplatform.jobs.testkit.RecordingJob;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobRunnerTest {

    private static final Duration HOUR = Duration.ofHours(1);
    private static final Instant T0 = Instant.parse("2026-12-20T10:00:00Z");

    private final InMemoryJobLeases fixedLeases = InMemoryJobLeases.at(T0);

    private static JobRunner runner(String instance, JobLeases leases, WorkGate gate, Job... jobs) {
        return new JobRunner(List.of(jobs), leases, gate, JobRunner.Settings.of(instance), Clock.systemUTC());
    }

    private static JobRunner runner(String instance, JobLeases leases, JobRunner.Settings settings, Job... jobs) {
        return new JobRunner(List.of(jobs), leases, WorkGate.OPEN, settings, Clock.systemUTC());
    }

    @Test
    void aOneInstanceJobRunsOnOneInstanceAndOncePerInterval() {
        RecordingJob onA = RecordingJob.oneInstance("daily.purge", Duration.ofDays(1));
        RecordingJob onB = RecordingJob.oneInstance("daily.purge", Duration.ofDays(1));
        JobRunner a = runner("instance-a", fixedLeases, WorkGate.OPEN, onA);
        JobRunner b = runner("instance-b", fixedLeases, WorkGate.OPEN, onB);
        a.cycle("daily.purge");
        b.cycle("daily.purge");
        a.cycle("daily.purge");
        assertEquals(1, onA.runs() + onB.runs());
        JobState s = a.state("daily.purge").orElseThrow();
        assertEquals(Outcome.OK, s.lastOutcome());
        assertNull(s.holder());
        assertEquals(T0.plus(Duration.ofDays(1)), s.nextDue());

        fixedLeases.advance(Duration.ofHours(23));
        b.cycle("daily.purge");
        assertEquals(1, onA.runs() + onB.runs(), "not due yet");
        fixedLeases.advance(Duration.ofHours(1));
        b.cycle("daily.purge");
        assertEquals(2, onA.runs() + onB.runs());
        assertEquals(1, onB.runs());
    }

    @Test
    void anEveryInstanceJobRunsOnEachWithoutALease() {
        RecordingJob onA = RecordingJob.everyInstance("guard.recheck", Duration.ofSeconds(5));
        RecordingJob onB = RecordingJob.everyInstance("guard.recheck", Duration.ofSeconds(5));
        JobRunner a = runner("instance-a", null, WorkGate.OPEN, onA);
        JobRunner b = runner("instance-b", null, WorkGate.OPEN, onB);
        a.cycle("guard.recheck");
        b.cycle("guard.recheck");
        assertEquals(1, onA.runs());
        assertEquals(1, onB.runs());
        assertEquals(0, onA.seen().get(0).fence());
        assertEquals(Outcome.OK, a.state("guard.recheck").orElseThrow().lastOutcome());
        assertTrue(b.state("guard.recheck").isPresent());
    }

    @Test
    void theContextCarriesTheFenceAndTheJobsOwnGate() {
        ManualGate erase = new ManualGate("erase-log");
        ManualGate licence = new ManualGate("licence");
        WorkGate gate = WorkGate.of(List.of(erase, licence), List.of(), Duration.ZERO, Clock.systemUTC());
        RecordingJob job = new RecordingJob("notices", HOUR, Job.Scope.ONE_INSTANCE, Set.of("erase-log"));
        JobRunner a = runner("instance-a", fixedLeases, gate, job);
        a.cycle("notices");
        JobContext c = job.seen().get(0);
        assertEquals("notices", c.name());
        assertEquals(1, c.fence());
        assertEquals(Set.of("erase-log"), c.gate().conditions());
        assertTrue(job.heldAtEnd().get(0));
    }

    @Test
    void aClosedGateSkipsTheRunAndKeepsItDue() {
        ManualGate erase = new ManualGate("erase-log");
        WorkGate gate = WorkGate.of(List.of(erase), List.of(), Duration.ZERO, Clock.systemUTC());
        RecordingJob job = RecordingJob.oneInstance("callbacks", HOUR);
        JobRunner a = runner("instance-a", fixedLeases, gate, job);
        erase.close(JobCode.JOB_GATE_CLOSED, "RESTORE");
        a.cycle("callbacks");
        assertEquals(0, job.runs());
        JobState s = a.state("callbacks").orElseThrow();
        assertEquals(Outcome.SKIPPED_GATE, s.lastOutcome());
        assertEquals("JOB_GATE_CLOSED", s.lastCode());
        assertNull(s.holder());
        erase.open();
        a.cycle("callbacks");
        assertEquals(1, job.runs(), "runs as soon as the gate opens, without waiting an interval");
    }

    @Test
    void aJobGatedByNothingRunsWhileTheGateIsClosed() {
        ManualGate erase = new ManualGate("erase-log");
        erase.close(null, "RESTORE");
        WorkGate gate = WorkGate.of(List.of(erase), List.of(), Duration.ZERO, Clock.systemUTC());
        RecordingJob purge = new RecordingJob("purge", HOUR, Job.Scope.ONE_INSTANCE, Set.of());
        RecordingJob guarded = new RecordingJob("guarded", HOUR, Job.Scope.EVERY_INSTANCE, WorkGate.ALL);
        JobRunner a = runner("instance-a", fixedLeases, gate, purge, guarded);
        a.cycle("purge");
        a.cycle("guarded");
        assertEquals(1, purge.runs());
        assertEquals(0, guarded.runs());
        assertEquals(Outcome.SKIPPED_GATE, a.state("guarded").orElseThrow().lastOutcome());
    }

    @Test
    void aFailureIsRecordedWithItsOwnCodeAndLoggedOnceWithoutItsText() {
        RecordingJob job = RecordingJob.oneInstance("reviews", HOUR)
                .failWith(new WorkGateTest.CodedFailure(JobCode.JOB_CHECK_FAILED, "pat.doe@example.test"));
        JobRunner a = runner("instance-a", fixedLeases, WorkGate.OPEN, job);
        try (LogCapture log = new LogCapture(JobRunner.class)) {
            a.cycle("reviews");
            JobState s = a.state("reviews").orElseThrow();
            assertEquals(Outcome.FAILED, s.lastOutcome());
            assertEquals("JOB_CHECK_FAILED", s.lastCode());
            assertEquals(T0.plus(HOUR), s.nextDue(), "tried again at its next interval");
            fixedLeases.advance(HOUR);
            a.cycle("reviews");
            assertEquals(2, job.runs());
            assertEquals(1, log.lines().size(), log.all());
            String line = log.lines().get(0);
            assertTrue(line.startsWith("WARNING") && line.contains("JOB_FAILED") && line.contains("reviews")
                    && line.contains("JOB_CHECK_FAILED") && line.contains("R-"), line);
            assertFalse(log.all().contains("pat.doe"), log.all());
            assertFalse(log.all().contains("THROWN"), "no stack trace either");

            job.failWith(null);
            fixedLeases.advance(HOUR);
            a.cycle("reviews");
            assertEquals(2, log.lines().size(), log.all());
            assertTrue(log.lines().get(1).startsWith("INFO") && log.lines().get(1).contains("reviews"), log.all());
        }
    }

    @Test
    void aFailureWithoutACodeIsRecordedAsJobFailed() {
        RecordingJob job = RecordingJob.oneInstance("reviews", HOUR).failWith(new IllegalStateException("x"));
        JobRunner a = runner("instance-a", fixedLeases, WorkGate.OPEN, job);
        a.cycle("reviews");
        assertEquals("JOB_FAILED", a.state("reviews").orElseThrow().lastCode());
    }

    @Test
    void theListenerIsToldEveryRun() {
        List<String> told = new CopyOnWriteArrayList<>();
        RecordingJob job = RecordingJob.everyInstance("tick", Duration.ofSeconds(1));
        JobRunner a = runner("instance-a", null, WorkGate.OPEN, job);
        a.onRun((name, outcome, took) -> told.add(name + " " + outcome + " " + !took.isNegative()));
        a.cycle("tick");
        assertEquals(List.of("tick OK true"), told);
    }

    @Test
    void aStoreThatIsDownIsLoggedOnceAndNothingRuns() {
        RecordingJob job = RecordingJob.oneInstance("reviews", HOUR);
        JobRunner a = runner("instance-a", fixedLeases, WorkGate.OPEN, job);
        fixedLeases.down(true);
        try (LogCapture log = new LogCapture(JobRunner.class)) {
            a.cycle("reviews");
            a.cycle("reviews");
            a.cycle("reviews");
            assertEquals(0, job.runs());
            assertEquals(1, log.lines().size(), log.all());
            assertTrue(log.lines().get(0).contains("JOB_STORE_FAILED"), log.all());
            JobException e = assertThrows(JobException.class, () -> a.state("reviews"));
            assertEquals(JobCode.JOB_STORE_FAILED, e.code());
            fixedLeases.down(false);
            a.cycle("reviews");
            assertEquals(1, job.runs());
        }
    }

    @Test
    void theLeaseIsRenewedWhileALongRunGoesOn() throws Exception {
        InMemoryJobLeases leases = new InMemoryJobLeases();
        JobRunner.Settings oneSecond = new JobRunner.Settings("instance-a", Duration.ofSeconds(1), Duration.ofSeconds(5));
        RecordingJob slow = RecordingJob.oneInstance("export", HOUR).takes(Duration.ofMillis(2500));
        RecordingJob other = RecordingJob.oneInstance("export", HOUR);
        JobRunner a = runner("instance-a", leases, oneSecond, slow);
        JobRunner b = runner("instance-b", leases, JobRunner.Settings.of("instance-b"), other);
        Thread run = new Thread(() -> a.cycle("export"));
        run.start();
        assertTrue(slow.awaitStart(Duration.ofSeconds(5)));
        Thread.sleep(1700);
        b.cycle("export");
        assertEquals(0, other.runs(), "the lease was renewed past its first second");
        run.join(5000);
        assertEquals(List.of(true), slow.heldAtEnd());
        assertEquals(Outcome.OK, leases.read("export").orElseThrow().lastOutcome());
        a.stop();
        b.stop();
    }

    @Test
    void aLeaseTakenOverIsNoticedByTheRunAndLogged() throws Exception {
        InMemoryJobLeases leases = new InMemoryJobLeases();
        JobRunner.Settings oneSecond = new JobRunner.Settings("instance-a", Duration.ofSeconds(1), Duration.ofSeconds(5));
        RecordingJob held = RecordingJob.oneInstance("export", HOUR).holdEach();
        RecordingJob taker = RecordingJob.oneInstance("export", HOUR);
        JobRunner a = runner("instance-a", leases, oneSecond, held);
        JobRunner b = runner("instance-b", leases, JobRunner.Settings.of("instance-b"), taker);
        try (LogCapture log = new LogCapture(JobRunner.class)) {
            Thread run = new Thread(() -> a.cycle("export"));
            run.start();
            assertTrue(held.awaitStart(Duration.ofSeconds(5)));
            leases.expire("export");
            b.cycle("export");
            assertEquals(1, taker.runs(), "taken over after its lease ended");
            Thread.sleep(800);
            held.release();
            run.join(5000);
            assertEquals(List.of(false), held.heldAtEnd(), "the run was told it no longer holds the job");
            assertTrue(log.all().contains("JOB_LEASE_LOST") && log.all().contains("export"), log.all());
            JobState s = leases.read("export").orElseThrow();
            assertEquals(Outcome.OK, s.lastOutcome(), "the old holder wrote nothing over the new one's run");
        }
        a.stop();
        b.stop();
    }

    @Test
    void startRunsOnTheTimerAndStopInterruptsAfterTheGraceAndFreesTheLease() throws Exception {
        InMemoryJobLeases leases = new InMemoryJobLeases();
        JobRunner.Settings shortGrace = new JobRunner.Settings("instance-a", Duration.ofMinutes(5), Duration.ofMillis(200));
        RecordingJob held = RecordingJob.oneInstance("export", Duration.ofSeconds(1)).holdEach();
        JobRunner a = runner("instance-a", leases, shortGrace, held);
        a.start();
        assertTrue(held.awaitStart(Duration.ofSeconds(5)), "the first run comes about one interval after start");
        assertEquals("instance-a", leases.read("export").orElseThrow().holder());
        long before = System.nanoTime();
        a.stop();
        assertTrue(Duration.ofNanos(System.nanoTime() - before).toMillis() < 3000);
        JobState s = leases.read("export").orElseThrow();
        assertNull(s.holder(), "the lease is freed");
        assertNull(s.lastOutcome(), "no run recorded for the run cut off");
        RecordingJob next = RecordingJob.oneInstance("export", Duration.ofSeconds(1));
        runner("instance-b", leases, JobRunner.Settings.of("instance-b"), next).cycle("export");
        assertEquals(1, next.runs(), "still due for another instance");
    }

    @Test
    void aJobThatIgnoresTheInterruptKeepsItsLeaseUntilTheLeaseRunsOut() throws Exception {
        InMemoryJobLeases leases = new InMemoryJobLeases();
        JobRunner.Settings shortLease = new JobRunner.Settings("instance-a", Duration.ofSeconds(2), Duration.ofMillis(100));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch let = new CountDownLatch(1);
        Job stubborn = new Job() {
            public String name() {
                return "export";
            }

            public Duration every() {
                return Duration.ofSeconds(1);
            }

            public void run(JobContext context) {
                started.countDown();
                while (true) {
                    try {
                        if (let.await(10, TimeUnit.SECONDS)) return;
                    } catch (InterruptedException ignored) {
                        // this job ignores the interrupt on purpose
                    }
                }
            }
        };
        JobRunner a = runner("instance-a", leases, shortLease, stubborn);
        RecordingJob other = RecordingJob.oneInstance("export", Duration.ofSeconds(1));
        JobRunner b = runner("instance-b", leases, JobRunner.Settings.of("instance-b"), other);
        try (LogCapture log = new LogCapture(JobRunner.class)) {
            a.start();
            assertTrue(started.await(5, TimeUnit.SECONDS));
            a.stop();
            assertEquals("instance-a", leases.read("export").orElseThrow().holder(),
                    "a job still running keeps its lease");
            assertTrue(log.all().contains("export") && log.all().contains("run out"), log.all());
            b.cycle("export");
            assertEquals(0, other.runs(), "never two runs at once");
            Thread.sleep(2600);
            b.cycle("export");
            assertEquals(1, other.runs(), "taken over once the lease, no longer renewed, ran out");
        } finally {
            let.countDown();
        }
    }

    @Test
    void anErrorFromAJobIsAFailureAndTheTimerGoesOn() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        Job broken = new Job() {
            public String name() {
                return "tick";
            }

            public Duration every() {
                return Duration.ofSeconds(1);
            }

            public Scope scope() {
                return Scope.EVERY_INSTANCE;
            }

            public void run(JobContext context) {
                runs.incrementAndGet();
                throw new AssertionError("pat.doe@example.test");
            }
        };
        JobRunner a = runner("instance-a", null, WorkGate.OPEN, broken);
        try (LogCapture log = new LogCapture(JobRunner.class)) {
            a.cycle("tick");
            assertEquals(Outcome.FAILED, a.state("tick").orElseThrow().lastOutcome());
            assertEquals("JOB_FAILED", a.state("tick").orElseThrow().lastCode());
            a.start();
            long until = System.nanoTime() + Duration.ofSeconds(6).toNanos();
            while (runs.get() < 3 && System.nanoTime() < until) Thread.sleep(50);
            a.stop();
            assertTrue(runs.get() >= 3, "the timer kept going: " + runs.get());
            assertFalse(log.all().contains("pat.doe"), log.all());
        }
    }

    @Test
    void aGateConditionTheAppDoesNotHaveIsNamedOnceAtStart() {
        ManualGate erase = new ManualGate("erase-log");
        WorkGate gate = WorkGate.of(List.of(erase), List.of(), Duration.ZERO, Clock.systemUTC());
        try (LogCapture log = new LogCapture(JobRunner.class)) {
            runner("instance-a", fixedLeases, gate,
                    new RecordingJob("export", HOUR, Job.Scope.ONE_INSTANCE, Set.of("eraselog", "erase-log")));
            assertEquals(1, log.lines().size(), log.all());
            String line = log.lines().get(0);
            assertTrue(line.startsWith("INFO") && line.contains("export") && line.contains("eraselog")
                    && !line.contains("erase-log,"), line);
        }
    }

    @Test
    void aRunWhoseOutcomeCannotBeRecordedIsToldAsAStoreFailure() {
        List<Outcome> told = new CopyOnWriteArrayList<>();
        JobLeases failingFinish = new JobLeases() {
            public java.util.OptionalLong claim(String job, String holder, Duration lease) {
                return fixedLeases.claim(job, holder, lease);
            }

            public boolean renew(String job, String holder, long fence, Duration lease) {
                return fixedLeases.renew(job, holder, fence, lease);
            }

            public boolean finish(String job, String holder, long fence, Outcome outcome, String code, Duration next) {
                throw new JobException(JobCode.JOB_STORE_FAILED, "the store is down");
            }

            public void release(String job, String holder, long fence) {
                fixedLeases.release(job, holder, fence);
            }

            public java.util.Optional<JobState> read(String job) {
                return fixedLeases.read(job);
            }
        };
        RecordingJob job = RecordingJob.oneInstance("reviews", HOUR);
        JobRunner a = runner("instance-a", failingFinish, WorkGate.OPEN, job);
        a.onRun((name, outcome, took) -> told.add(outcome));
        try (LogCapture log = new LogCapture(JobRunner.class)) {
            a.cycle("reviews");
            assertEquals(List.of(Outcome.STORE_FAILED), told);
            assertTrue(log.all().contains("JOB_STORE_FAILED"), log.all());
            assertFalse(log.all().contains("JOB_LEASE_LOST"), log.all());
        }
    }

    @Test
    void namesAndSettingsAreCheckedWithEveryProblemListed() {
        JobException bad = assertThrows(JobException.class,
                () -> runner("instance-a", fixedLeases, WorkGate.OPEN, RecordingJob.oneInstance("Bad Name", HOUR)));
        assertEquals(JobCode.JOB_NAME_INVALID, bad.code());
        assertTrue(bad.getMessage().contains("Bad Name"));
        JobException twice = assertThrows(JobException.class, () -> runner("instance-a", fixedLeases, WorkGate.OPEN,
                RecordingJob.oneInstance("same", HOUR), RecordingJob.everyInstance("same", HOUR)));
        assertEquals(JobCode.JOB_NAME_INVALID, twice.code());

        JobException settings = assertThrows(JobException.class, () -> new JobRunner(
                List.of(RecordingJob.oneInstance("fast", Duration.ofMillis(10)),
                        RecordingJob.oneInstance("slow", Duration.ofDays(8))),
                null, WorkGate.OPEN, new JobRunner.Settings("with space", Duration.ZERO, Duration.ofHours(1)),
                Clock.systemUTC()));
        assertEquals(JobCode.JOB_SETTINGS_INVALID, settings.code());
        String m = settings.getMessage();
        for (String named : List.of("fast", "slow", "instance", "lease", "stop", "lease store")) {
            assertTrue(m.contains(named), "names " + named + ": " + m);
        }
    }
}
