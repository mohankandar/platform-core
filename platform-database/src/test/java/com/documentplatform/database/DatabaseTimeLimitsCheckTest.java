package com.securedoc.platform.api.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseTimeLimitsCheckTest {

    private static MockEnvironment limits(String statement, String idle, String socket) {
        MockEnvironment environment = new MockEnvironment();
        if (statement != null) environment.setProperty(DatabaseTimeLimitsCheck.STATEMENT, statement);
        if (idle != null) environment.setProperty(DatabaseTimeLimitsCheck.IDLE_IN_TRANSACTION, idle);
        if (socket != null) environment.setProperty(DatabaseTimeLimitsCheck.SOCKET, socket);
        return environment;
    }

    @Test
    void limitsThatAreSetAndInOrderAreAccepted() {
        assertDoesNotThrow(() -> DatabaseTimeLimitsCheck.check(limits("120", "600", "150")));
    }

    @Test
    void noLimitIsRefused() {
        for (String none : new String[] {"0", "-1", "", "two minutes", "1.5"}) {
            assertThrows(IllegalStateException.class,
                    () -> DatabaseTimeLimitsCheck.check(limits(none, "600", "150")), "statement " + none);
            assertThrows(IllegalStateException.class,
                    () -> DatabaseTimeLimitsCheck.check(limits("120", none, "150")), "idle " + none);
            assertThrows(IllegalStateException.class,
                    () -> DatabaseTimeLimitsCheck.check(limits("120", "600", none)), "socket " + none);
        }
        assertThrows(IllegalStateException.class, () -> DatabaseTimeLimitsCheck.check(limits(null, "600", "150")));
    }

    @Test
    void theConnectionWaitsLongerThanTheServerSoTheServerCutsFirstAndSaysWhy() {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> DatabaseTimeLimitsCheck.check(limits("120", "600", "120")));
        assertTrue(refused.getMessage().contains(DatabaseTimeLimitsCheck.SOCKET), refused.getMessage());
    }
}
