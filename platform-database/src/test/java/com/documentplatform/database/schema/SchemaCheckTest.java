package com.documentplatform.database.schema;

import com.documentplatform.errors.HasPlatformCode;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.List;

import static com.documentplatform.database.schema.TestSchemaCode.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The steps every module's start-up table check makes, in today's order, on a throwaway PostgreSQL. Made-up tables
 * {@code tst_item} and {@code tst_item_change}, version table {@code tst_schema_version}, expected version 2.
 */
class SchemaCheckTest {

    static final String RUN_STEP = "run the test schema step (Flyway location db/platform/test, history table tst_schema_history)";
    static final String VERSION_TABLE = "create table tst_schema_version (version integer not null)";
    static final String ITEM = "create table tst_item (id integer primary key)";
    static final String CHANGE = "create table tst_item_change (id integer)";
    static final String[] ALL_GRANTS = {"grant select, insert, update on {s}.tst_item to {u}",
            "grant select, insert on {s}.tst_item_change to {u}", "grant select on {s}.tst_schema_version to {u}"};

    static SchemaCheck check() {
        return SchemaCheck.of("Test tables", "tst_schema_version", 2, CODES)
                .table("tst_item", "SELECT", "INSERT", "UPDATE")
                .table("tst_item_change", "SELECT", "INSERT")
                .runStep(RUN_STEP);
    }

    static Pg atVersion(int version) {
        Pg db = new Pg().exec(VERSION_TABLE, ITEM, CHANGE);
        if (version > 0) db.exec("insert into tst_schema_version values (1)", "insert into tst_schema_version values (" + version + ")");
        return db;
    }

    static SchemaCheck.Failed fails(SchemaCheck check, DataSource ds) {
        SchemaCheck.Failed f = assertThrows(SchemaCheck.Failed.class, () -> check.verify(ds));
        assertEquals(f.code(), HasPlatformCode.codeOf(f).orElseThrow(), "the code is found as every module's is");
        return f;
    }

    @Test
    void tablesAtTheVersionWithTheirRightsPass() {
        Pg db = atVersion(2);
        SchemaCheck.Result r = check().verify(db.user(ALL_GRANTS));
        assertEquals(List.of(), r.missingOptionalIndexes());
    }

    @Test
    void noTableAtAllIsTablesMissingNamingThemAndTheRunStep() {
        Pg db = new Pg();
        SchemaCheck.Failed f = fails(check(), db.user());
        assertEquals(TST_TABLES_MISSING, f.code());
        assertEquals("Test tables missing (expected version 2): tst_item, tst_item_change do not exist in the database "
                + "schema the app connects to; " + RUN_STEP + ".", f.getMessage());
    }

    @Test
    void oneMissingTableIsNamedInTheSingular() {
        SchemaCheck one = SchemaCheck.of("Test table", "tst_schema_version", 2, CODES).table("tst_item", "SELECT")
                .runStep(RUN_STEP);
        SchemaCheck.Failed f = fails(one, new Pg().user());
        assertEquals("Test table missing (expected version 2): tst_item does not exist in the database schema the app "
                + "connects to; " + RUN_STEP + ".", f.getMessage());
    }

    @Test
    void someTablesWithoutTheVersionTableIsAnUnknownVersion() {
        Pg db = new Pg().exec(ITEM);
        SchemaCheck.Failed f = fails(check(), db.user());
        assertEquals(TST_VERSION_UNKNOWN, f.code());
        assertEquals("Test tables at an unknown version (table tst_schema_version missing), expected version 2: "
                + RUN_STEP + ".", f.getMessage());
    }

    @Test
    void anEmptyVersionTableIsAnUnknownVersion() {
        Pg db = atVersion(0);
        SchemaCheck.Failed f = fails(check(), db.user(ALL_GRANTS));
        assertEquals(TST_VERSION_UNKNOWN, f.code());
        assertTrue(f.getMessage().contains("(tst_schema_version is empty)"), f.getMessage());
    }

    @Test
    void anOlderOrNewerVersionIsRefusedBeforeMissingTables() {
        Pg older = new Pg().exec(VERSION_TABLE, ITEM, "insert into tst_schema_version values (1)");
        SchemaCheck.Failed o = fails(check(), older.user("grant select on {s}.tst_schema_version to {u}"));
        assertEquals(TST_VERSION_OLDER, o.code(), "version first, then the missing table");
        assertEquals("Test tables at version 1, expected version 2: " + RUN_STEP + ".", o.getMessage());

        Pg newer = atVersion(3);
        SchemaCheck.Failed n = fails(check(), newer.user(ALL_GRANTS));
        assertEquals(TST_VERSION_NEWER, n.code());
        assertEquals("Test tables at version 3, newer than this app expects (version 2): install the app release that "
                + "matches the database, or restore the database.", n.getMessage());
    }

    @Test
    void aTableMissingAtTheVersionIsIncomplete() {
        Pg db = new Pg().exec(VERSION_TABLE, ITEM, "insert into tst_schema_version values (2)");
        SchemaCheck.Failed f = fails(check(), db.user("grant select on {s}.tst_schema_version to {u}"));
        assertEquals(TST_TABLES_INCOMPLETE, f.code());
        assertEquals("Test tables missing at version 2: tst_item_change; " + RUN_STEP + ".", f.getMessage());
    }

    @Test
    void aMissingRightNamesTheRightTheTableAndEveryGrant() {
        Pg db = atVersion(2);
        SchemaCheck.Failed f = fails(check(), db.user("grant select, insert on {s}.tst_item to {u}",
                "grant select, insert on {s}.tst_item_change to {u}", "grant select on {s}.tst_schema_version to {u}"));
        assertEquals(TST_PRIVILEGES_MISSING, f.code());
        assertEquals("The app's database user lacks UPDATE on tst_item: grant SELECT, INSERT, UPDATE on tst_item, "
                + "SELECT, INSERT on tst_item_change and SELECT on tst_schema_version to that user.", f.getMessage());
    }

    @Test
    void noReadOnTheVersionTableIsAMissingRightBeforeTheVersionIsRead() {
        Pg db = atVersion(2);
        SchemaCheck.Failed f = fails(check(), db.user());
        assertEquals(TST_PRIVILEGES_MISSING, f.code());
        assertTrue(f.getMessage().startsWith("The app's database user lacks SELECT on tst_schema_version: "), f.getMessage());
    }

    @Test
    void aModuleMayGiveItsOwnGrantWords() {
        Pg db = atVersion(2);
        SchemaCheck.Failed f = fails(check().grants("grant SELECT, INSERT, UPDATE on the tst_ tables to that user"),
                db.user("grant select on {s}.tst_schema_version to {u}"));
        assertEquals("The app's database user lacks SELECT, INSERT, UPDATE on tst_item: grant SELECT, INSERT, UPDATE on "
                + "the tst_ tables to that user.", f.getMessage());
    }

    @Test
    void aFunctionMustBeThereAndExecutable() {
        SchemaCheck withFunction = check().function("tst_purge(integer)", "EXECUTE");
        Pg absent = atVersion(2);
        SchemaCheck.Failed a = fails(withFunction, absent.user(ALL_GRANTS));
        assertEquals(TST_TABLES_INCOMPLETE, a.code());
        assertEquals("Test tables missing at version 2: function tst_purge(integer); " + RUN_STEP + ".", a.getMessage());

        Pg denied = atVersion(2).exec("create function tst_purge(days integer) returns integer language sql as 'select 0'",
                "revoke execute on function tst_purge(integer) from public");
        SchemaCheck.Failed d = fails(withFunction, denied.user(ALL_GRANTS));
        assertEquals(TST_PRIVILEGES_MISSING, d.code());
        assertTrue(d.getMessage().startsWith("The app's database user lacks EXECUTE on function tst_purge(integer): "),
                d.getMessage());

        Pg granted = atVersion(2).exec("create function tst_purge(days integer) returns integer language sql as 'select 0'",
                "revoke execute on function tst_purge(integer) from public");
        String[] grants = java.util.stream.Stream.concat(java.util.Arrays.stream(ALL_GRANTS),
                java.util.stream.Stream.of("grant execute on function {s}.tst_purge(integer) to {u}")).toArray(String[]::new);
        withFunction.verify(granted.user(grants));
    }

    @Test
    void aMissingOptionalIndexIsListedNeverRefused() {
        SchemaCheck withIndex = check().optionalIndex("tst_item_fast");
        Pg without = atVersion(2);
        assertEquals(List.of("tst_item_fast"), withIndex.verify(without.user(ALL_GRANTS)).missingOptionalIndexes());
        Pg with = atVersion(2).exec("create index tst_item_fast on tst_item (id)");
        assertEquals(List.of(), withIndex.verify(with.user(ALL_GRANTS)).missingOptionalIndexes());
    }

    @Test
    void theDmlOnlyFactsAreAskedOnlyWhenWanted() {
        Pg db = atVersion(2);
        SchemaCheck.Result plain = check().verify(db.owner);
        assertEquals(List.of(), plain.ownedTables(), "not asked");
        assertFalse(plain.mayCreateInSchema(), "not asked");

        SchemaCheck.Result owner = check().dmlOnly().verify(db.owner);
        assertEquals(List.of("tst_item", "tst_item_change", "tst_schema_version"), owner.ownedTables());
        assertTrue(owner.mayCreateInSchema());
        assertTrue(owner.userTooPowerful());
    }

    @Test
    void aDmlOnlyUserIsNotTooPowerful() {
        Pg db = atVersion(2);
        SchemaCheck.Result r = check().dmlOnly().verify(db.user(ALL_GRANTS));
        assertEquals(List.of(), r.ownedTables());
        assertFalse(r.mayCreateInSchema());
        assertFalse(r.userTooPowerful());
    }

    /** The common case: the user owns no checked table but may create objects in the schema. */
    @Test
    void aUserThatMayCreateButOwnsNothingIsTooPowerful() {
        Pg db = atVersion(2);
        String[] grants = java.util.stream.Stream.concat(java.util.Arrays.stream(ALL_GRANTS),
                java.util.stream.Stream.of("grant create on schema {s} to {u}")).toArray(String[]::new);
        SchemaCheck.Result r = check().dmlOnly().verify(db.user(grants));
        assertEquals(List.of(), r.ownedTables());
        assertTrue(r.mayCreateInSchema());
        assertTrue(r.userTooPowerful());
    }

    /** A superuser is a member of every role, so it counts as owning every table, as monitoring's check says. */
    @Test
    void aSuperuserOwnsEveryTable() {
        Pg db = atVersion(2);
        SchemaCheck.Result r = check().dmlOnly().verify(db.user("alter role {u} superuser"));
        assertEquals(List.of("tst_item", "tst_item_change", "tst_schema_version"), r.ownedTables());
        assertTrue(r.userTooPowerful());
    }

    @Test
    void aDatabaseThatCannotBeReachedIsCheckFailedWithTheSqlStateOnly() {
        Pg db = atVersion(2);
        DataSource wrong = db.login(db.userName() + "_nobody", "not-the-password");
        SchemaCheck.Failed f = fails(check(), wrong);
        assertEquals(TST_CHECK_FAILED, f.code());
        assertNull(f.getCause(), "a driver message can name the host, port and login");
        assertTrue(f.getMessage().matches("Test tables could not be checked: the database could not be reached or "
                + "refused the check \\(SQL state [0-9A-Z]{5}\\)\\."), f.getMessage());
    }

    /** E's (b): no message names the database's address, port or login, whatever the failure. */
    @Test
    void noMessageNamesTheAddressPortOrLogin() {
        Pg db = atVersion(0);
        List<SchemaCheck.Failed> failures = List.of(fails(check(), db.user(ALL_GRANTS)),
                fails(check(), db.login(db.userName() + "_nobody", "not-the-password")));
        for (SchemaCheck.Failed f : failures) {
            String m = f.getMessage();
            assertFalse(m.contains(db.host()), m);
            assertFalse(m.contains(String.valueOf(db.port())), m);
            assertFalse(m.contains(db.userName()), m);
            assertFalse(m.contains("not-the-password"), m);
        }
    }

    @Test
    void aWrongDeclarationIsAProgrammingError() {
        assertThrows(IllegalArgumentException.class, () -> SchemaCheck.of("Test tables", "tst_schema_version", 0, CODES));
        assertThrows(IllegalArgumentException.class, () -> SchemaCheck.of("Test tables", "tst schema", 1, CODES));
        assertThrows(IllegalArgumentException.class, () -> check().table("tst_item", "DROP"));
        assertThrows(IllegalArgumentException.class, () -> check().table("tst_x"));
        assertThrows(IllegalArgumentException.class, () -> check().table("tst_x; drop table y", "SELECT"));
        assertThrows(IllegalArgumentException.class, () -> check().function("tst_purge(integer)", "SELECT"));
        assertThrows(IllegalStateException.class, () -> SchemaCheck.of("Test tables", "tst_schema_version", 1, CODES)
                .runStep(RUN_STEP).verify(new Pg().owner), "no table declared");
        assertThrows(IllegalStateException.class, () -> SchemaCheck.of("Test tables", "tst_schema_version", 1, CODES)
                .table("tst_item", "SELECT").verify(new Pg().owner), "no run step");
    }
}
