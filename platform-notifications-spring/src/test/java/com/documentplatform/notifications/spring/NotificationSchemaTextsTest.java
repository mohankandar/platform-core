package com.documentplatform.notifications.spring;

import com.documentplatform.notifications.jdbc.NotificationSchema;
import com.documentplatform.notifications.jdbc.NotificationSchemaException;
import com.documentplatform.notifications.jdbc.NotificationSchemaException.Problem;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.*;

/** The full text of each refusal of the notif_ tables' start-up check, which IT reads at a failed start. */
class NotificationSchemaTextsTest {

    private static final String RUN_STEP = "run the schema step (db/platform/notifications) before starting the app";

    private static String refusal(DataSource ds) {
        return assertThrows(NotificationSchemaException.class, () -> NotificationSchema.verify(ds)).getMessage();
    }

    @Test
    void eachRefusalSaysWhatIsWrongAndWhatToDo() {
        Db noVersion = Db.migrated();
        noVersion.exec("drop table notif_schema_version");
        assertEquals("Notifications tables at an unknown version (table notif_schema_version missing), expected version "
                + "1: " + RUN_STEP + ".", refusal(noVersion.owner));

        Db emptyVersion = Db.migrated();
        emptyVersion.exec("delete from notif_schema_version");
        assertEquals("Notifications tables at an unknown version (notif_schema_version is empty), expected version 1: "
                + RUN_STEP + ".", refusal(emptyVersion.owner));

        Db newer = Db.migrated();
        newer.exec("update notif_schema_version set version = 2");
        assertEquals("Notifications tables at version 2, newer than this app expects (version 1): install the app "
                + "release that matches the database, or restore the database.", refusal(newer.owner));

        assertEquals("The app's database user lacks DELETE on notif_tenant: grant SELECT, INSERT, UPDATE and DELETE on "
                + "the notif_ tables (and SELECT on notif_schema_version) to that user.",
                refusal(Db.migrated().appUser("select, insert, update")));
    }

    /** A failed check carries the SQL state only: a driver's message can name the host, port and login. */
    @Test
    void aFailedCheckCarriesNoDriverException() {
        Connection connection = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Connection.class}, (p, m, a) -> {
                    if (m.getName().equals("close")) return null;
                    throw new SQLException("connection to db.internal:5432 as made_up_login failed", "08006");
                });
        DataSource failing = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{DataSource.class}, (p, m, a) -> {
                    if (m.getName().equals("getConnection")) return connection;
                    throw new UnsupportedOperationException(m.getName());
                });
        NotificationSchemaException e = assertThrows(NotificationSchemaException.class,
                () -> NotificationSchema.verify(failing));
        assertEquals(Problem.CHECK_FAILED, e.problem());
        assertEquals("Notifications tables could not be checked: the database could not be reached or refused the check "
                + "(SQL state 08006).", e.getMessage());
        assertNull(e.getCause());
    }
}
