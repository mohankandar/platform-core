package com.documentplatform.database;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseTimeLimitsTest {

    private static DatabaseCode refused(Duration statement, Duration idle, Duration socket) {
        return (DatabaseCode) assertThrows(DatabaseRefusedException.class,
                () -> new DatabaseTimeLimits(statement, idle, socket)).platformCode();
    }

    private static Duration s(long seconds) {
        return Duration.ofSeconds(seconds);
    }

    @Test
    void thePlatformsLimitsAreTheDefaults() {
        assertEquals(new DatabaseTimeLimits(s(120), s(600), s(150)), DatabaseTimeLimits.PLATFORM);
    }

    @Test
    void anAppMayCutSoonerButNeverLater() {
        assertDoesNotThrow(() -> new DatabaseTimeLimits(s(30), s(60), s(45)));
        assertEquals(DatabaseCode.DATABASE_TIME_LIMIT_INVALID, refused(s(121), s(600), s(150)));
        assertEquals(DatabaseCode.DATABASE_TIME_LIMIT_INVALID, refused(s(120), s(601), s(150)));
        assertEquals(DatabaseCode.DATABASE_TIME_LIMIT_INVALID, refused(s(120), s(600), s(151)));
    }

    @Test
    void noLimitIsRefused() {
        for (Duration none : new Duration[] {null, Duration.ZERO, s(-1), Duration.ofMillis(1500),
                Duration.ofSeconds(Long.MAX_VALUE)}) {
            assertEquals(DatabaseCode.DATABASE_TIME_LIMIT_INVALID, refused(none, s(600), s(150)), "statement " + none);
            assertEquals(DatabaseCode.DATABASE_TIME_LIMIT_INVALID, refused(s(120), none, s(150)), "idle " + none);
            assertEquals(DatabaseCode.DATABASE_TIME_LIMIT_INVALID, refused(s(120), s(600), none), "socket " + none);
        }
    }

    @Test
    void theRefusalNamesTheLimitAndItsLongest() {
        DatabaseRefusedException refused = assertThrows(DatabaseRefusedException.class,
                () -> new DatabaseTimeLimits(s(120), s(900), s(150)));
        assertEquals(Map.of("limit", "idle-in-transaction-timeout", "longest", "600s"), refused.details());
        assertTrue(refused.getMessage().contains("idle-in-transaction-timeout"), refused.getMessage());
    }

    @Test
    void theConnectionWaitsLongerThanTheServerSoTheServerCutsFirstAndSaysWhy() {
        assertEquals(DatabaseCode.DATABASE_TIME_LIMITS_OUT_OF_ORDER, refused(s(120), s(600), s(120)));
        assertEquals(DatabaseCode.DATABASE_TIME_LIMITS_OUT_OF_ORDER, refused(s(60), s(600), s(30)));
    }

    @Test
    void theLimitsReachTheDriverAsItsOwnProperties() {
        assertEquals(Map.of("options", "-c statement_timeout=30s -c idle_in_transaction_session_timeout=60s",
                "socketTimeout", "45"), new DatabaseTimeLimits(s(30), s(60), s(45)).driverProperties());
        assertEquals(DatabaseTimeLimits.DRIVER_PROPERTIES, DatabaseTimeLimits.PLATFORM.driverProperties().keySet());
    }

    @Test
    void anAddressCannotReplaceTheLimits() {
        for (String parameter : new String[] {"options=-c%20search_path%3Dx", "socketTimeout=0", "OPTIONS=x",
                "sockettimeout=0"}) {
            DatabaseRefusedException refused = assertThrows(DatabaseRefusedException.class,
                    () -> DatabaseTimeLimits.checkAddress("jdbc:postgresql://localhost/app?" + parameter), parameter);
            assertEquals(DatabaseCode.DATABASE_TIME_LIMITS_REPLACED, refused.platformCode());
            assertFalse(refused.getMessage().contains("search_path"), refused.getMessage());
        }
        assertDoesNotThrow(() -> DatabaseTimeLimits.checkAddress(
                "jdbc:postgresql://localhost/app?ApplicationName=app&currentSchema=app"));
        assertDoesNotThrow(() -> DatabaseTimeLimits.checkAddress("jdbc:postgresql://localhost/app"));
    }
}
