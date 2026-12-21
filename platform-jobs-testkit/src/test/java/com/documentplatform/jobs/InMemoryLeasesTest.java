package com.documentplatform.jobs;

import com.documentplatform.jobs.testkit.InMemoryJobLeases;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class InMemoryLeasesTest extends LeasesContract {

    private final InMemoryJobLeases leases = InMemoryJobLeases.at(Instant.parse("2026-12-20T10:00:00Z"));

    @Override
    protected JobLeases leases() {
        return leases;
    }

    @Override
    protected void pass(Duration time) {
        leases.advance(time);
    }

    @Test
    void downFailsWithTheStoreCode() {
        leases.down(true);
        JobException e = assertThrows(JobException.class, () -> leases.claim("a.job", "one", HOUR));
        assertEquals(JobCode.JOB_STORE_FAILED, e.code());
    }
}
