package com.documentplatform.jobs;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rules every {@link JobLeases} keeps, run against the in-memory and the Postgres store. Time moves through
 * {@link #pass(Duration)}: the in-memory store moves its own clock, the Postgres one sleeps.
 */
public abstract class LeasesContract {

    protected static final Duration SHORT = Duration.ofMillis(300);
    protected static final Duration HOUR = Duration.ofHours(1);

    protected abstract JobLeases leases();

    protected abstract void pass(Duration time) throws InterruptedException;

    @Test
    void theFirstClaimMakesTheRowAndHoldsIt() {
        OptionalLong fence = leases().claim("a.job", "one", HOUR);
        assertEquals(OptionalLong.of(1), fence);
        JobState s = leases().read("a.job").orElseThrow();
        assertEquals("one", s.holder());
        assertNotNull(s.leaseUntil());
        assertNotNull(s.lastStarted());
        assertNull(s.lastOutcome());
    }

    @Test
    void aHeldJobIsNotClaimedByAnother() {
        assertTrue(leases().claim("a.job", "one", HOUR).isPresent());
        assertTrue(leases().claim("a.job", "two", HOUR).isEmpty());
        assertTrue(leases().claim("a.job", "one", HOUR).isEmpty(), "not even by its own holder twice");
    }

    @Test
    void anEndedLeaseIsTakenOverWithAGreaterFence() throws InterruptedException {
        long first = leases().claim("a.job", "one", SHORT).orElseThrow();
        pass(SHORT.multipliedBy(2));
        long second = leases().claim("a.job", "two", HOUR).orElseThrow();
        assertEquals(first + 1, second);
        assertEquals("two", leases().read("a.job").orElseThrow().holder());
        assertFalse(leases().finish("a.job", "one", first, Outcome.OK, null, HOUR), "the old holder writes nothing");
        assertFalse(leases().renew("a.job", "one", first, HOUR));
    }

    @Test
    void finishFreesTheLeaseAndSetsTheNextDueFromTheStart() throws InterruptedException {
        long fence = leases().claim("a.job", "one", HOUR).orElseThrow();
        assertTrue(leases().finish("a.job", "one", fence, Outcome.OK, null, HOUR));
        JobState s = leases().read("a.job").orElseThrow();
        assertNull(s.holder());
        assertNull(s.leaseUntil());
        assertEquals(Outcome.OK, s.lastOutcome());
        assertEquals(s.lastStarted().plus(HOUR), s.nextDue());
        assertTrue(leases().claim("a.job", "two", HOUR).isEmpty(), "not due again for an hour");
    }

    @Test
    void aShortIntervalMakesItDueAgain() throws InterruptedException {
        long fence = leases().claim("a.job", "one", HOUR).orElseThrow();
        assertTrue(leases().finish("a.job", "one", fence, Outcome.OK, null, SHORT));
        pass(SHORT.multipliedBy(2));
        assertTrue(leases().claim("a.job", "two", HOUR).isPresent());
    }

    @Test
    void aSkipKeepsItDue() {
        long fence = leases().claim("a.job", "one", HOUR).orElseThrow();
        assertTrue(leases().finish("a.job", "one", fence, Outcome.SKIPPED_GATE, "ERASE_LOG_RESTORE_DETECTED", null));
        JobState s = leases().read("a.job").orElseThrow();
        assertEquals(Outcome.SKIPPED_GATE, s.lastOutcome());
        assertEquals("ERASE_LOG_RESTORE_DETECTED", s.lastCode());
        assertTrue(leases().claim("a.job", "two", HOUR).isPresent(), "still due");
    }

    @Test
    void aFailureIsRecordedWithItsCode() {
        long fence = leases().claim("a.job", "one", HOUR).orElseThrow();
        assertTrue(leases().finish("a.job", "one", fence, Outcome.FAILED, "JOB_FAILED", HOUR));
        JobState s = leases().read("a.job").orElseThrow();
        assertEquals(Outcome.FAILED, s.lastOutcome());
        assertEquals("JOB_FAILED", s.lastCode());
    }

    @Test
    void renewKeepsAnotherOut() throws InterruptedException {
        long fence = leases().claim("a.job", "one", SHORT).orElseThrow();
        for (int i = 0; i < 3; i++) {
            pass(SHORT.dividedBy(2));
            assertTrue(leases().renew("a.job", "one", fence, SHORT));
        }
        assertTrue(leases().claim("a.job", "two", HOUR).isEmpty());
    }

    @Test
    void releaseFreesItAndKeepsItDue() {
        long fence = leases().claim("a.job", "one", HOUR).orElseThrow();
        leases().release("a.job", "one", fence);
        JobState s = leases().read("a.job").orElseThrow();
        assertNull(s.holder());
        assertNull(s.lastOutcome(), "no run recorded");
        assertTrue(leases().claim("a.job", "two", HOUR).isPresent());
    }

    @Test
    void releaseByAnOldHolderDoesNothing() throws InterruptedException {
        long first = leases().claim("a.job", "one", SHORT).orElseThrow();
        pass(SHORT.multipliedBy(2));
        leases().claim("a.job", "two", HOUR).orElseThrow();
        leases().release("a.job", "one", first);
        assertEquals("two", leases().read("a.job").orElseThrow().holder());
    }

    @Test
    void jobsAreApart() {
        assertTrue(leases().claim("a.job", "one", HOUR).isPresent());
        assertTrue(leases().claim("b.job", "two", HOUR).isPresent());
        assertTrue(leases().read("c.job").isEmpty());
    }
}
