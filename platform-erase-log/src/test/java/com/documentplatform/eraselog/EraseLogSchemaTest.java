package com.documentplatform.eraselog;

import com.documentplatform.eraselog.jdbc.EraseLogSchema;
import com.documentplatform.eraselog.jdbc.EraseLogSchemaException;
import com.documentplatform.eraselog.jdbc.EraseLogSchemaException.Problem;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.*;

/** xc-schemas-6, -10 (P037): every outcome of the erase log's startup check, each with its code. */
class EraseLogSchemaTest {

    private static Problem problem(DataSource ds) {
        return assertThrows(EraseLogSchemaException.class, () -> EraseLogSchema.verify(ds)).problem();
    }

    @Test
    void startupRefusalCodes() {
        Pg unknown = Pg.migrated();
        unknown.exec("drop table " + EraseLogSchema.VERSION_TABLE);
        assertEquals(Problem.ERL_VERSION_UNKNOWN, problem(unknown.owner), "no version table, but the tables");

        Pg empty = Pg.migrated();
        empty.exec("delete from " + EraseLogSchema.VERSION_TABLE);
        assertEquals(Problem.ERL_VERSION_UNKNOWN, problem(empty.owner), "an empty version table");

        Pg older = Pg.migrated();
        older.exec("update " + EraseLogSchema.VERSION_TABLE + " set version = 0");
        assertEquals(Problem.ERL_VERSION_OLDER, problem(older.owner));

        Pg newer = Pg.migrated();
        newer.exec("update " + EraseLogSchema.VERSION_TABLE + " set version = " + (EraseLogSchema.VERSION + 1));
        assertEquals(Problem.ERL_VERSION_NEWER, problem(newer.owner));

        Pg incomplete = Pg.migrated();
        incomplete.exec("drop table erl_position");
        assertEquals(Problem.ERL_TABLES_INCOMPLETE, problem(incomplete.owner));

        assertDoesNotThrow(() -> EraseLogSchema.verify(Pg.migrated().owner), "the schema step's tables pass");
    }

    private static final String RUN_STEP = "run the erase log schema step (Flyway location db/platform/erase-log, "
            + "history table erl_schema_history) before starting the app";

    private static String refusal(DataSource ds) {
        return assertThrows(EraseLogSchemaException.class, () -> EraseLogSchema.verify(ds)).getMessage();
    }

    /** The full text of each refusal, which IT reads at a failed start. */
    @Test
    void eachRefusalSaysWhatIsWrongAndWhatToDo() {
        assertEquals("ERL_TABLES_MISSING: Erase log table missing (expected version 3): erl_position does not exist in "
                + "the database schema the app connects to; " + RUN_STEP + ".", refusal(Pg.empty().owner));

        Pg unknown = Pg.migrated();
        unknown.exec("drop table erl_schema_version");
        assertEquals("ERL_VERSION_UNKNOWN: Erase log table at an unknown version (table erl_schema_version missing), "
                + "expected version 3: " + RUN_STEP + ".", refusal(unknown.owner));

        Pg empty = Pg.migrated();
        empty.exec("delete from erl_schema_version");
        assertEquals("ERL_VERSION_UNKNOWN: Erase log table at an unknown version (erl_schema_version is empty), "
                + "expected version 3: " + RUN_STEP + ".", refusal(empty.owner));

        Pg older = Pg.migrated();
        older.exec("update erl_schema_version set version = 2");
        assertEquals("ERL_VERSION_OLDER: Erase log table at version 2, expected version 3: " + RUN_STEP + ".",
                refusal(older.owner));

        Pg newer = Pg.migrated();
        newer.exec("update erl_schema_version set version = 4");
        assertEquals("ERL_VERSION_NEWER: Erase log table at version 4, newer than this app expects (version 3): "
                + "install the app release that matches the database, or restore the database.", refusal(newer.owner));

        Pg incomplete = Pg.migrated();
        incomplete.exec("drop table erl_position");
        assertEquals("ERL_TABLES_INCOMPLETE: Erase log table missing at version 3: erl_position; " + RUN_STEP + ".",
                refusal(incomplete.owner));

        assertEquals("ERL_PRIVILEGES_MISSING: The app's database user lacks UPDATE on erl_position: grant SELECT, INSERT "
                + "and UPDATE on erl_position (and SELECT on erl_schema_version) to that user.",
                refusal(Pg.migrated().appUser("select, insert")));
    }

    @Test
    void aDatabaseThatFailsDuringTheCheckGivesCheckFailedWithoutItsText() {
        EraseLogSchemaException e = assertThrows(EraseLogSchemaException.class,
                () -> EraseLogSchema.verify(failingDataSource()));
        assertEquals(Problem.ERL_CHECK_FAILED, e.problem());
        assertEquals(e.problem(), e.platformCode());
        assertTrue(e.getMessage().contains("SQL state 08006"), e.getMessage());
        assertFalse(e.getMessage().contains("Planted-Db-Pw"), e.getMessage());
        assertNull(e.getCause());
    }

    /** A DataSource whose connections fail on every statement, with a planted secret in the driver's text. */
    static DataSource failingDataSource() {
        Object connection = Proxy.newProxyInstance(EraseLogSchemaTest.class.getClassLoader(),
                new Class<?>[]{java.sql.Connection.class}, (p, m, a) -> {
                    if (m.getName().equals("close")) return null;
                    throw new SQLException("connection lost, password=Planted-Db-Pw", "08006");
                });
        return (DataSource) Proxy.newProxyInstance(EraseLogSchemaTest.class.getClassLoader(),
                new Class<?>[]{DataSource.class}, (p, m, a) -> {
                    if (m.getName().equals("getConnection")) return connection;
                    throw new UnsupportedOperationException(m.getName());
                });
    }
}
