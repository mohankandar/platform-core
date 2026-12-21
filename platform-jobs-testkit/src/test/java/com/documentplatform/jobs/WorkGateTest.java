package com.documentplatform.jobs;

import com.documentplatform.errors.HasPlatformCode;
import com.documentplatform.errors.PlatformCode;
import com.documentplatform.jobs.testkit.ManualGate;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkGateTest {

    private static final Instant T0 = Instant.parse("2026-12-20T10:00:00Z");
    private static final UUID ENTITY = UUID.fromString("00000000-0000-4000-8000-000000000001");

    private final MovingClock clock = new MovingClock();
    private final ManualGate erase = new ManualGate("erase-log");
    private final ManualGate licence = new ManualGate("licence");
    private final ManualGate keys = new ManualGate("entity-keys");

    private WorkGate gate(Duration cache) {
        return WorkGate.of(List.of(erase, licence), List.of(keys), cache, clock);
    }

    @Test
    void aGateWithoutConditionsIsOpen() {
        assertTrue(WorkGate.OPEN.check().open());
        assertTrue(WorkGate.OPEN.check(ENTITY).open());
        assertEquals(Set.of(), WorkGate.OPEN.conditions());
    }

    @Test
    void theFirstClosedConditionDecidesWithItsNameAndCode() {
        WorkGate g = gate(Duration.ZERO);
        assertTrue(g.check().open());
        licence.close(JobCode.JOB_GATE_CLOSED, "EXPIRED_GRACE_OVER");
        WorkGate.Decision d = g.check();
        assertFalse(d.open());
        assertEquals("licence", d.condition());
        assertEquals(JobCode.JOB_GATE_CLOSED, d.code());
        assertEquals("EXPIRED_GRACE_OVER", d.reason());
        erase.close(null, "RESTORE");
        assertEquals("erase-log", g.check().condition(), "in order");
    }

    @Test
    void anEntityIsCheckedAfterTheAppWideConditions() {
        WorkGate g = gate(Duration.ZERO);
        keys.closeFor(ENTITY);
        assertTrue(g.check().open(), "the app-wide check ignores entity conditions");
        WorkGate.Decision d = g.check(ENTITY);
        assertFalse(d.open());
        assertEquals("entity-keys", d.condition());
        assertTrue(g.check(UUID.randomUUID()).open());
        erase.close(null, "RESTORE");
        assertEquals("erase-log", g.check(ENTITY).condition());
    }

    @Test
    void onlyRestrictsToTheNamedConditionsAndIgnoresUnknownNames() {
        WorkGate g = gate(Duration.ZERO);
        erase.close(null, "RESTORE");
        assertTrue(g.only(Set.of("licence", "not-here")).check().open());
        assertFalse(g.only(Set.of("erase-log")).check().open());
        assertFalse(g.only(WorkGate.ALL).check().open());
        assertTrue(g.only(Set.of()).check().open());
        assertTrue(g.only(Set.of()).check(ENTITY).open());
        assertEquals(Set.of("erase-log", "licence", "entity-keys"), g.conditions());
        assertEquals(Set.of("licence"), g.only(Set.of("licence", "not-here")).conditions());
    }

    @Test
    void answersAreKeptForTheCacheTime() {
        WorkGate g = gate(Duration.ofSeconds(30));
        for (int i = 0; i < 100; i++) {
            g.check(ENTITY);
        }
        assertEquals(1, erase.calls());
        assertEquals(1, keys.calls(), "once per entity, not once per item");
        erase.close(null, "RESTORE");
        assertTrue(g.check().open(), "the kept answer");
        clock.advance(Duration.ofSeconds(31));
        assertFalse(g.check().open());
        assertEquals(2, erase.calls());
    }

    @Test
    void aConditionThatThrowsIsClosedWithItsCodeAndNoText() {
        WorkGate g = gate(Duration.ZERO);
        erase.failWith(new CodedFailure(JobCode.JOB_STORE_FAILED, "secret-looking text"));
        WorkGate.Decision d = g.check();
        assertFalse(d.open());
        assertEquals("erase-log", d.condition());
        assertEquals(JobCode.JOB_STORE_FAILED, d.code());
        assertEquals("CHECK_FAILED", d.reason());
        erase.failWith(new IllegalStateException("x"));
        assertNull(g.check().code());
    }

    @Test
    void namesAreCheckedAndUnique() {
        JobException bad = assertThrows(JobException.class,
                () -> WorkGate.of(List.of(new ManualGate("Erase Log")), List.of(), Duration.ZERO, clock));
        assertEquals(JobCode.JOB_NAME_INVALID, bad.code());
        JobException twice = assertThrows(JobException.class,
                () -> WorkGate.of(List.of(new ManualGate("x")), List.of(new ManualGate("x")), Duration.ZERO, clock));
        assertEquals(JobCode.JOB_NAME_INVALID, twice.code());
        assertThrows(JobException.class,
                () -> WorkGate.of(List.of(), List.of(), Duration.ofMinutes(11), clock));
    }

    @Test
    void oneObjectMayBeBothKindsUnderOneName() {
        ManualGate both = new ManualGate("intake-paused");
        WorkGate g = WorkGate.of(List.of(both), List.of(both), Duration.ZERO, clock);
        assertEquals(Set.of("intake-paused"), g.conditions());
        both.closeFor(ENTITY);
        assertTrue(g.check().open());
        assertFalse(g.check(ENTITY).open());
    }

    @Test
    void aChangeIsLoggedOnceEachWay() {
        try (LogCapture log = new LogCapture(CachingGate.class)) {
            WorkGate g = gate(Duration.ZERO);
            g.check();
            erase.close(JobCode.JOB_STORE_FAILED, "RESTORE");
            g.check();
            g.check();
            g.check();
            erase.open();
            g.check();
            g.check();
            assertEquals(2, log.lines().size(), log.all());
            assertTrue(log.lines().get(0).contains("JOB_GATE_CLOSED") && log.lines().get(0).contains("erase-log")
                    && log.lines().get(0).contains("JOB_STORE_FAILED"), log.all());
            assertTrue(log.lines().get(1).contains("JOB_GATE_OPEN"), log.all());
        }
    }

    @Test
    void aReasonThatIsNotAFixedWordIsLeftOutOfTheLog() {
        try (LogCapture log = new LogCapture(CachingGate.class)) {
            WorkGate g = gate(Duration.ZERO);
            erase.close(JobCode.JOB_STORE_FAILED, "restored for pat.doe@example.test");
            g.check();
            erase.open();
            g.check();
            erase.close(JobCode.JOB_STORE_FAILED, "RESTORE_DETECTED");
            g.check();
            assertFalse(log.all().contains("pat.doe"), log.all());
            assertTrue(log.lines().get(0).contains("reason withheld"), log.all());
            assertTrue(log.lines().get(2).contains("RESTORE_DETECTED"), log.all());
        }
    }

    static final class CodedFailure extends RuntimeException implements HasPlatformCode {
        private final PlatformCode code;

        CodedFailure(PlatformCode code, String text) {
            super(text);
            this.code = code;
        }

        @Override
        public PlatformCode platformCode() {
            return code;
        }
    }

    static final class MovingClock extends Clock {
        private Instant now = T0;

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
