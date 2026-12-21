package com.documentplatform.jobs.jdbc;

import com.documentplatform.jobs.JobCode;
import com.documentplatform.jobs.JobException;
import com.documentplatform.jobs.JobLeases;
import com.documentplatform.jobs.LeasesContract;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The contract on Postgres, as the DML-only app user; and what only a real database shows. */
class PostgresLeasesTest extends LeasesContract {

    private final Pg db = Pg.migrated();
    private final JobLeases leases = new PostgresJobLeases(db.appUser("select, insert, update"));

    @Override
    protected JobLeases leases() {
        return leases;
    }

    @Override
    protected void pass(Duration time) throws InterruptedException {
        Thread.sleep(time.toMillis());
    }

    @Test
    void eightInstancesAtOnceGiveOneHolder() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<OptionalLong>> claims = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                String holder = "instance-" + i;
                claims.add(pool.submit((Callable<OptionalLong>) () -> leases.claim("race.job", holder, HOUR)));
            }
            int held = 0;
            for (Future<OptionalLong> f : claims) {
                if (f.get().isPresent()) held++;
            }
            assertEquals(1, held);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void timesAreTheDatabasesOwn() {
        leases.claim("a.job", "one", HOUR).orElseThrow();
        var s = leases.read("a.job").orElseThrow();
        assertFalse(s.now().isBefore(s.lastStarted()), "now() of the same database");
        assertEquals(s.lastStarted().plus(HOUR), s.leaseUntil());
    }

    @Test
    void anUnreachableDatabaseIsTheStoreCodeWithoutTheAddress() {
        PGSimpleDataSource nowhere = new PGSimpleDataSource();
        nowhere.setURL("jdbc:postgresql://127.0.0.1:1/none?connectTimeout=2");
        nowhere.setUser("nobody");
        nowhere.setPassword("not-a-secret");
        JobException e = assertThrows(JobException.class,
                () -> new PostgresJobLeases(nowhere).claim("a.job", "one", HOUR));
        assertEquals(JobCode.JOB_STORE_FAILED, e.code());
        assertFalse(e.getMessage().contains("127.0.0.1"));
        assertFalse(e.getMessage().contains("nobody"));
        assertTrue(e.getMessage().contains("SQL state"));
    }

    @Test
    void theTableRefusesABadNameOrHolder() {
        assertThrows(JobException.class, () -> leases.claim("Bad Name", "one", HOUR));
        assertThrows(JobException.class, () -> leases.claim("a.job", "with space", HOUR));
    }
}
