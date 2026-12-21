package com.documentplatform.jobs.monitoring;

import com.documentplatform.jobs.JobCode;
import com.documentplatform.jobs.JobRunner;
import com.documentplatform.jobs.Outcome;
import com.documentplatform.jobs.WorkGate;
import com.documentplatform.jobs.testkit.InMemoryJobLeases;
import com.documentplatform.jobs.testkit.RecordingJob;
import com.documentplatform.monitoring.CheckState;
import com.documentplatform.monitoring.DependencyCheck;
import com.documentplatform.monitoring.Verdict;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class JobChecksTest {

    private static final Duration HOUR = Duration.ofHours(1);

    private final InMemoryJobLeases leases = InMemoryJobLeases.at(Instant.parse("2026-12-20T10:00:00Z"));
    private final JobRunner runner = new JobRunner(
            List.of(RecordingJob.oneInstance("reviews", HOUR), RecordingJob.everyInstance("recheck", HOUR)),
            leases, WorkGate.OPEN, JobRunner.Settings.of("instance-a"), Clock.systemUTC());

    private Verdict verdict() throws Exception {
        return JobChecks.of(runner, "reviews").check();
    }

    @Test
    void oneCheckPerJobNeverRequired() {
        List<DependencyCheck> checks = JobChecks.of(runner);
        assertEquals(List.of("job:reviews", "job:recheck"), checks.stream().map(DependencyCheck::name).toList());
        for (DependencyCheck c : checks) {
            assertEquals("jobs", c.group());
            assertFalse(c.requiredAtStartup());
        }
    }

    @Test
    void workingBeforeTheFirstRunAndAfterOne() throws Exception {
        assertEquals(CheckState.WORKING, verdict().state());
        long fence = leases.claim("reviews", "instance-a", HOUR).orElseThrow();
        leases.finish("reviews", "instance-a", fence, Outcome.OK, null, HOUR);
        Verdict v = verdict();
        assertEquals(CheckState.WORKING, v.state());
        assertEquals("OK", String.valueOf(v.details().get("lastOutcome")));
    }

    @Test
    void aFailedRunHasProblemsWithTheJobsCode() throws Exception {
        long fence = leases.claim("reviews", "instance-a", HOUR).orElseThrow();
        leases.finish("reviews", "instance-a", fence, Outcome.FAILED, "MOD_DRIFT", HOUR);
        Verdict v = verdict();
        assertEquals(CheckState.HAVING_PROBLEMS, v.state());
        assertEquals(JobCode.JOB_FAILED, v.code());
        assertEquals("MOD_DRIFT", v.details().get("lastCode"));
    }

    @Test
    void aLostLeaseHasProblems() throws Exception {
        long fence = leases.claim("reviews", "instance-a", HOUR).orElseThrow();
        leases.finish("reviews", "instance-a", fence, Outcome.LEASE_LOST, null, HOUR);
        assertEquals(JobCode.JOB_LEASE_LOST, verdict().code());
    }

    @Test
    void aSkipByTheGateIsWorkingEvenWhenLong() throws Exception {
        long fence = leases.claim("reviews", "instance-a", HOUR).orElseThrow();
        leases.finish("reviews", "instance-a", fence, Outcome.SKIPPED_GATE, "ERASE_LOG_RESTORE_DETECTED", null);
        leases.advance(Duration.ofHours(10));
        Verdict v = verdict();
        assertEquals(CheckState.WORKING, v.state());
        assertEquals("ERASE_LOG_RESTORE_DETECTED", v.details().get("lastCode"));
    }

    @Test
    void noRunFinishedWithinThreeIntervalsIsOverdue() throws Exception {
        long fence = leases.claim("reviews", "instance-a", HOUR).orElseThrow();
        leases.finish("reviews", "instance-a", fence, Outcome.OK, null, HOUR);
        leases.advance(Duration.ofHours(3).plusMinutes(59));
        assertEquals(CheckState.WORKING, verdict().state());
        leases.advance(Duration.ofMinutes(2));
        Verdict v = verdict();
        assertEquals(CheckState.HAVING_PROBLEMS, v.state());
        assertEquals(JobCode.JOB_OVERDUE, v.code());
    }

    @Test
    void anUnreadableStoreIsDown() throws Exception {
        leases.down(true);
        Verdict v = verdict();
        assertEquals(CheckState.DOWN, v.state());
        assertEquals(JobCode.JOB_STORE_FAILED, v.code());
    }

    @Test
    void anEveryInstanceJobReportsThisInstancesRuns() throws Exception {
        assertEquals(CheckState.WORKING, JobChecks.of(runner, "recheck").check().state());
    }
}
