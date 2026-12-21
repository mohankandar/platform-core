package com.documentplatform.licensing.jdbc;

import com.documentplatform.licensing.AllowanceType;
import com.documentplatform.licensing.LicenceStore;
import com.documentplatform.licensing.usage.ChainCheck;
import com.documentplatform.licensing.usage.ChainHead;
import com.documentplatform.licensing.usage.UsageEntry;
import com.documentplatform.licensing.usage.UsageRecord;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.documentplatform.licensing.jdbc.LicensingSchemaException.Problem.*;
import static org.junit.jupiter.api.Assertions.*;

/** The Postgres stores, run as the DML-only app user the install guide asks for. */
class PostgresStoresTest {

    private static final String DML = "select, insert, update, delete";
    private static final YearMonth NOV = YearMonth.of(2026, 11);

    private static UsageEntry entry(long amount) {
        return new UsageEntry("ENT-0001", "PRODUCT_A", AllowanceType.PAGES_PER_MONTH, NOV, amount, true,
                Instant.parse("2026-11-21T10:00:00Z"));
    }

    @Test
    void theLedgerChainsAndMovesTheHead() {
        Pg db = Pg.migrated();
        PostgresUsageLedger ledger = new PostgresUsageLedger(db.appUser(DML));
        assertTrue(ledger.head().isEmpty());
        assertTrue(ledger.verifyChain().intact());
        UsageRecord r1 = ledger.append(entry(10));
        UsageRecord r2 = ledger.append(entry(20));
        assertEquals(r1.hash(), r2.previousHash());
        assertEquals(new ChainHead(2, r2.hash()), ledger.head().orElseThrow());
        assertEquals(List.of(r1, r2), ledger.records());
        assertTrue(ledger.verifyChain().intact());
        assertEquals(30, ledger.usage("ENT-0001", "PRODUCT_A", AllowanceType.PAGES_PER_MONTH, NOV));
        assertEquals(0, ledger.usage("ENT-0001", "PRODUCT_A", AllowanceType.PAGES_PER_MONTH, NOV.plusMonths(1)));
    }

    private static UsageEntry at(String time) {
        return new UsageEntry("ENT-0001", "PRODUCT_A", AllowanceType.PAGES_PER_MONTH, NOV, 1, true,
                Instant.parse(time));
    }

    /** P055 (LV-22): PostgreSQL keeps microseconds; a clock finer than that must not break the chain. */
    @Test
    void aTimeFinerThanAMicrosecondKeepsTheChainIntact() {
        PostgresUsageLedger ledger = new PostgresUsageLedger(Pg.migrated().appUser(DML));
        UsageRecord windows = ledger.append(at("2026-11-21T10:00:00.1234567Z")); // a 100 ns clock
        assertTrue(ledger.verifyChain().intact(), ledger.verifyChain().message());
        UsageRecord linux = ledger.append(at("2026-11-21T10:00:00.123456999Z")); // a nanosecond clock
        UsageRecord up = ledger.append(at("2026-11-21T10:00:00.999999999Z")); // never rounded into the next second
        assertTrue(ledger.verifyChain().intact(), ledger.verifyChain().message());
        assertEquals(Instant.parse("2026-11-21T10:00:00.123456Z"), windows.recordedAt());
        assertEquals(Instant.parse("2026-11-21T10:00:00.123456Z"), linux.recordedAt());
        assertEquals(Instant.parse("2026-11-21T10:00:00.999999Z"), up.recordedAt());
        assertEquals(List.of(windows, linux, up), ledger.records(), "what append answered is what is stored");
    }

    @Test
    void aLongChainOnANanosecondClockVerifies() {
        PostgresUsageLedger ledger = new PostgresUsageLedger(Pg.migrated().appUser(DML));
        java.time.Clock nanos = new java.time.Clock() {
            private Instant now = Instant.parse("2026-11-21T10:00:00.000000001Z");

            @Override
            public java.time.ZoneId getZone() {
                return java.time.ZoneOffset.UTC;
            }

            @Override
            public java.time.Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now = now.plusNanos(123_456_789);
            }
        };
        for (int i = 0; i < 200; i++) {
            ledger.append(new UsageEntry("ENT-0001", "PRODUCT_A", AllowanceType.PAGES_PER_MONTH, NOV, i, true,
                    nanos.instant()));
        }
        ChainCheck c = ledger.verifyChain();
        assertTrue(c.intact(), c.message());
    }

    @Test
    void peakTypesTakeTheHighestReading() {
        Pg db = Pg.migrated();
        PostgresUsageLedger ledger = new PostgresUsageLedger(db.appUser(DML));
        for (long seats : new long[]{4, 9, 6}) {
            ledger.append(new UsageEntry("ENT-0001", "PRODUCT_A", AllowanceType.CONCURRENT_SEATS, NOV, seats, seats != 9,
                    Instant.parse("2026-11-21T10:00:00Z")));
        }
        assertEquals(9, ledger.usage("ENT-0001", "PRODUCT_A", AllowanceType.CONCURRENT_SEATS, NOV));
        assertEquals(6, ledger.billableUsage("ENT-0001", "PRODUCT_A", AllowanceType.CONCURRENT_SEATS, NOV));
    }

    @Test
    void deletingTheNewestRecordsIsDetected() {
        Pg db = Pg.migrated();
        PostgresUsageLedger ledger = new PostgresUsageLedger(db.appUser(DML));
        for (int i = 1; i <= 5; i++) {
            ledger.append(entry(i));
        }
        db.exec("delete from lic_usage where sequence >= 4");
        ChainCheck c = ledger.verifyChain();
        assertEquals(ChainCheck.Problem.USAGE_CHAIN_HEAD_MISMATCH, c.problem());
        assertEquals(4, c.brokenAtSequence());
        assertTrue(c.message().contains("the newest record(s) 4..5 were removed"), c.message());
    }

    @Test
    void deletingAllRecordsAndEditingTheHeadAreDetected() {
        Pg db = Pg.migrated();
        PostgresUsageLedger ledger = new PostgresUsageLedger(db.appUser(DML));
        ledger.append(entry(1));
        ledger.append(entry(2));
        db.exec("update lic_chain_head set hash = repeat('a', 64)");
        assertEquals(ChainCheck.Problem.USAGE_CHAIN_HEAD_MISMATCH, ledger.verifyChain().problem());
        db.exec("delete from lic_usage");
        assertEquals(ChainCheck.Problem.USAGE_CHAIN_HEAD_MISMATCH, ledger.verifyChain().problem());
    }

    @Test
    void anEditedRowIsDetected() {
        Pg db = Pg.migrated();
        PostgresUsageLedger ledger = new PostgresUsageLedger(db.appUser(DML));
        ledger.append(entry(1));
        ledger.append(entry(2));
        db.exec("update lic_usage set amount = 0 where sequence = 1");
        assertEquals(ChainCheck.Problem.USAGE_CHAIN_RECORD_EDITED, ledger.verifyChain().problem());
    }

    @Test
    void concurrentAppendsNeverShareASequence() throws Exception {
        Pg db = Pg.migrated();
        PostgresUsageLedger ledger = new PostgresUsageLedger(db.appUser(DML));
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<UsageRecord>> futures = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                long amount = i;
                futures.add(pool.submit(() -> ledger.append(entry(amount))));
            }
            for (Future<UsageRecord> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdown();
        }
        assertEquals(40, ledger.records().size());
        assertTrue(ledger.verifyChain().intact(), ledger.verifyChain().message());
    }

    @Test
    void lastSeenOnlyMovesForwardExceptThroughAReset() {
        Pg db = Pg.migrated();
        PostgresLastSeenStore store = new PostgresLastSeenStore(db.appUser(DML));
        Instant t = Instant.parse("2026-11-21T10:00:00Z");
        assertTrue(store.lastSeen().isEmpty());
        store.advanceTo(t);
        store.advanceTo(t.minusSeconds(3600));
        assertEquals(t, store.lastSeen().orElseThrow());
        store.advanceTo(t.plusSeconds(5));
        assertEquals(t.plusSeconds(5), store.lastSeen().orElseThrow());
        assertFalse(store.resetApplied("RST-1"));
        // P045, SEC-13: the app's user cannot; the schema owner, who applies the signed reset, can.
        assertEquals(com.documentplatform.licensing.ResetRefusal.RESET_NEEDS_OWNER,
                assertThrows(com.documentplatform.licensing.ResetException.class,
                        () -> store.resetTo(t.minusSeconds(86400), "RST-1")).code());
        assertFalse(store.resetApplied("RST-1"), "rolled back");
        new PostgresLastSeenStore(db.owner).resetTo(t.minusSeconds(86400), "RST-1");
        assertEquals(t.minusSeconds(86400), store.lastSeen().orElseThrow());
        assertTrue(store.resetApplied("RST-1"));
        assertThrows(LicensingStoreException.class, () -> new PostgresLastSeenStore(db.owner).resetTo(t, "RST-1"),
                "a reset works once");
        assertEquals(t.minusSeconds(86400), store.lastSeen().orElseThrow());
    }

    /** P045, SEC-13: what the runtime user did to bring an expired or older licence back. */
    @Test
    void theRuntimeUserCannotUndoTheClockRuleOrBringBackAnOlderLicence() throws Exception {
        Pg db = Pg.migrated();
        DataSource app = db.appUser("select, insert, update, delete, truncate");
        Instant t = Instant.parse("2026-11-21T10:00:00Z");
        new PostgresLastSeenStore(app).advanceTo(t);
        new PostgresLastSeenStore(db.owner).resetTo(t.minusSeconds(60), "RST-1");
        PostgresLicenceStore licences = new PostgresLicenceStore(app);
        LicenceStore.Stored v1 = new LicenceStore.Stored("{v1}", "LIC-1", 1, "TEN-1", LocalDate.parse("2026-01-01"), t);
        licences.put(LicenceStore.Slot.CURRENT, new LicenceStore.Stored("{v2}", "LIC-2", 2, "TEN-1",
                LocalDate.parse("2026-01-01"), t));
        for (String sql : List.of("update lic_last_seen set last_seen = last_seen - interval '30 days'",
                "update lic_last_seen set id = 2", "delete from lic_last_seen", "truncate lic_last_seen",
                "delete from lic_clock_reset", "update lic_clock_reset set reset_id = 'RST-X'",
                "truncate lic_clock_reset", "update lic_version_floor set version = 1", "delete from lic_version_floor",
                "truncate lic_version_floor", "select lic_keep_version_floor()")) {
            try (java.sql.Connection c = app.getConnection(); java.sql.Statement s = c.createStatement()) {
                assertThrows(java.sql.SQLException.class, () -> s.execute(sql), sql);
            }
        }
        // A temporary table named like the floor is not the one the trigger writes.
        try (java.sql.Connection c = app.getConnection(); java.sql.Statement s = c.createStatement()) {
            s.execute("create temporary table lic_version_floor (slot text primary key, version bigint)");
            s.execute("update lic_licence set version = 3");
        }
        assertEquals(3, db.count("select version from lic_version_floor where slot = 'CURRENT'"));
        licences.remove(LicenceStore.Slot.CURRENT);
        licences.put(LicenceStore.Slot.CURRENT, v1);
        assertEquals(3, licences.highestVersion(LicenceStore.Slot.CURRENT), "the older row does not lower the floor");
        assertEquals(t.minusSeconds(60), new PostgresLastSeenStore(app).lastSeen().orElseThrow());
    }

    /** P045, SEC-34, for this schema: no function looks a name up in pg_temp first. */
    @Test
    void everyFunctionHasAFixedSearchPath() {
        Pg db = Pg.migrated();
        assertTrue(db.count("select count(*) from pg_proc p where pronamespace = current_schema()::regnamespace") > 0);
        assertEquals(0, db.count("select count(*) from pg_proc p where pronamespace = current_schema()::regnamespace "
                + "and (proconfig is null or not exists (select 1 from unnest(proconfig) x where x like 'search_path=%pg_temp'))"));
    }

    @Test
    void licenceSlotsAndPromotion() {
        Pg db = Pg.migrated();
        PostgresLicenceStore store = new PostgresLicenceStore(db.appUser(DML));
        Instant now = Instant.parse("2026-11-21T10:00:00Z");
        LicenceStore.Stored v1 = new LicenceStore.Stored("{v1}", "LIC-1", 1, "TEN-1", LocalDate.parse("2026-01-01"), now);
        LicenceStore.Stored v2 = new LicenceStore.Stored("{v2}", "LIC-2", 2, "TEN-1", LocalDate.parse("2027-01-01"), now);
        store.put(LicenceStore.Slot.CURRENT, v1);
        store.put(LicenceStore.Slot.WAITING, v2);
        assertEquals(v1, store.get(LicenceStore.Slot.CURRENT).orElseThrow());
        store.promoteWaiting("LIC-OTHER");
        assertEquals(v1, store.get(LicenceStore.Slot.CURRENT).orElseThrow(), "only the named licence is promoted");
        store.promoteWaiting("LIC-2");
        assertEquals(v2, store.get(LicenceStore.Slot.CURRENT).orElseThrow());
        assertTrue(store.get(LicenceStore.Slot.WAITING).isEmpty());
        store.promoteWaiting("LIC-2"); // a second node: nothing happens
        assertEquals(v2, store.get(LicenceStore.Slot.CURRENT).orElseThrow());
    }

    @Test
    void schemaCheckCodes() {
        Pg empty = Pg.empty();
        assertEquals(LIC_TABLES_MISSING, problem(empty.owner));
        assertEquals(List.of(), empty.tables(), "the check created nothing");

        Pg older = Pg.migrated();
        older.exec("update lic_schema_version set version = 1");
        assertEquals(LIC_VERSION_OLDER, problem(older.owner));

        Pg newer = Pg.migrated();
        newer.exec("update lic_schema_version set version = 3");
        assertEquals(LIC_VERSION_NEWER, problem(newer.owner));

        Pg noVersion = Pg.migrated();
        noVersion.exec("drop table lic_schema_version");
        assertEquals(LIC_VERSION_UNKNOWN, problem(noVersion.owner));

        Pg incomplete = Pg.migrated();
        incomplete.exec("drop table lic_chain_head");
        LicensingSchemaException e = assertThrows(LicensingSchemaException.class, () -> LicensingSchema.verify(incomplete.owner));
        assertEquals(LIC_TABLES_INCOMPLETE, e.problem());
        assertEquals("Licensing tables missing at version 2: lic_chain_head; " + RUN_STEP + ".", e.getMessage());

        Pg noDelete = Pg.migrated();
        LicensingSchemaException rights = assertThrows(LicensingSchemaException.class,
                () -> LicensingSchema.verify(noDelete.appUser("select, insert, update")));
        assertEquals(LIC_PRIVILEGES_MISSING, rights.problem());
        assertTrue(rights.getMessage().startsWith("The app's database user lacks DELETE on lic_licence"));

        assertDoesNotThrow(() -> LicensingSchema.verify(Pg.migrated().appUser(DML)));
    }

    private static final String RUN_STEP = "run the licensing schema step (Flyway location db/platform/licensing, "
            + "history table lic_schema_history) before starting the app";

    private static String refusal(DataSource ds) {
        return assertThrows(LicensingSchemaException.class, () -> LicensingSchema.verify(ds)).getMessage();
    }

    /** The full text of each refusal, which IT reads at a failed start; the missing tables are named. */
    @Test
    void eachRefusalSaysWhatIsWrongAndWhatToDo() {
        assertEquals("Licensing tables missing (expected version 2): lic_licence, lic_last_seen, lic_clock_reset, "
                + "lic_usage, lic_chain_head, lic_notice_sent, lic_version_floor do not exist in the database schema the "
                + "app connects to; " + RUN_STEP + ".", refusal(Pg.empty().owner));

        Pg noVersion = Pg.migrated();
        noVersion.exec("drop table lic_schema_version");
        assertEquals("Licensing tables at an unknown version (table lic_schema_version missing), expected version 2: "
                + RUN_STEP + ".", refusal(noVersion.owner));

        Pg empty = Pg.migrated();
        empty.exec("delete from lic_schema_version");
        assertEquals("Licensing tables at an unknown version (lic_schema_version is empty), expected version 2: "
                + RUN_STEP + ".", refusal(empty.owner));

        Pg older = Pg.migrated();
        older.exec("update lic_schema_version set version = 1");
        assertEquals("Licensing tables at version 1, expected version 2: " + RUN_STEP + ".", refusal(older.owner));

        Pg newer = Pg.migrated();
        newer.exec("update lic_schema_version set version = 3");
        assertEquals("Licensing tables at version 3, newer than this app expects (version 2): install the app release "
                + "that matches the database, or restore the database.", refusal(newer.owner));

        Pg incomplete = Pg.migrated();
        incomplete.exec("drop table lic_usage", "drop table lic_chain_head");
        assertEquals("Licensing tables missing at version 2: lic_usage, lic_chain_head; " + RUN_STEP + ".",
                refusal(incomplete.owner));

        assertEquals("The app's database user lacks DELETE on lic_licence: grant them to that user as the licensing "
                + "install guide lists.", refusal(Pg.migrated().appUser("select, insert, update")));
    }

    /** A failed check carries the SQL state only: a driver's message can name the host, port and login. */
    @Test
    void aFailedCheckCarriesNoDriverException() {
        java.sql.Connection connection = (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{java.sql.Connection.class}, (p, m, a) -> {
                    if (m.getName().equals("close")) return null;
                    throw new java.sql.SQLException("connection to db.internal:5432 as made_up_login failed", "08006");
                });
        DataSource failing = (DataSource) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{DataSource.class}, (p, m, a) -> {
                    if (m.getName().equals("getConnection")) return connection;
                    throw new UnsupportedOperationException(m.getName());
                });
        LicensingSchemaException e = assertThrows(LicensingSchemaException.class, () -> LicensingSchema.verify(failing));
        assertEquals(LIC_CHECK_FAILED, e.problem());
        assertEquals("Licensing tables could not be checked: the database could not be reached or refused the check "
                + "(SQL state 08006).", e.getMessage());
        assertNull(e.getCause());
    }

    @Test
    void aNoticeIsClaimedOnceAcrossInstancesAndCanBeReleasedAndPurged() throws Exception {
        DataSource app = Pg.migrated().appUser(DML);
        Instant t = Instant.parse("2026-11-21T10:00:00Z");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<Boolean>> claims = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            // A new store per claim, like separate app instances on one database.
            claims.add(pool.submit(() -> new PostgresNoticeLog(app).claim("expiring:TEN-1:LIC-1:v1:ENT-1:30", t)));
        }
        int won = 0;
        for (Future<Boolean> f : claims) {
            won += f.get() ? 1 : 0;
        }
        pool.shutdown();
        assertEquals(1, won, "exactly one instance publishes");

        PostgresNoticeLog log = new PostgresNoticeLog(app);
        log.release("expiring:TEN-1:LIC-1:v1:ENT-1:30");
        assertTrue(log.claim("expiring:TEN-1:LIC-1:v1:ENT-1:30", t), "a released claim can be made again");
        assertTrue(log.claim("usage-near:TEN-1:ENT-1:2026-11", t.plusSeconds(3600)));
        assertEquals(1, log.purgeBefore(t.plusSeconds(60)));
        assertFalse(log.claim("usage-near:TEN-1:ENT-1:2026-11", t), "the newer claim is kept");
    }

    @Test
    void noTableHoldsSecretsPricesOrDocumentData() {
        Pg db = Pg.migrated();
        List<String> columns = new ArrayList<>();
        try (var c = db.owner.getConnection(); var s = c.createStatement();
             var rs = s.executeQuery("select table_name || '.' || column_name from information_schema.columns "
                     + "where table_schema = current_schema() order by 1")) {
            while (rs.next()) {
                columns.add(rs.getString(1));
            }
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
        for (String col : columns) {
            for (String word : List.of("price", "cost", "currency", "secret", "password", "private", "key", "document",
                    "content", "token")) {
                assertFalse(col.contains(word), col);
            }
        }
    }

    private static LicensingSchemaException.Problem problem(DataSource ds) {
        return assertThrows(LicensingSchemaException.class, () -> LicensingSchema.verify(ds)).problem();
    }

    /** xc-schemas-2 (P037): the runtime user has data rights only; every DDL statement is refused by the database. */
    @Test
    void theRuntimeUserCannotRunDdl() throws Exception {
        javax.sql.DataSource app = Pg.migrated().appUser(DML);
        String table = LicensingSchema.TABLES.get(0);
        for (String sql : java.util.List.of("create table lic_extra (x int)", "alter table " + table + " add column note text",
                "drop table " + table)) {
            try (java.sql.Connection c = app.getConnection(); java.sql.Statement s = c.createStatement()) {
                java.sql.SQLException e = org.junit.jupiter.api.Assertions.assertThrows(java.sql.SQLException.class,
                        () -> s.execute(sql), sql);
                org.junit.jupiter.api.Assertions.assertEquals("42501", e.getSQLState(), sql + ": " + e.getMessage());
            }
        }
    }
}
