package com.securedoc.platform.api.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseTlsCheckTest {

    @Test
    void aDatabaseOnThisMachineNeedsNoTls() {
        for (String url : new String[] {
                "jdbc:postgresql://localhost:5432/securedoc",
                "jdbc:postgresql://LOCALHOST/securedoc",
                "jdbc:postgresql://127.0.0.1:5432/securedoc",
                "jdbc:postgresql://127.1.2.3/securedoc",
                "jdbc:postgresql://[::1]:5432/securedoc",
                "jdbc:postgresql:securedoc",
                "jdbc:postgresql:///securedoc",
                "jdbc:postgresql://localhost:5432,127.0.0.1:5433/securedoc"}) {
            assertTrue(DatabaseTlsCheck.problem(url).isEmpty(), url);
        }
    }

    @Test
    void aDatabaseElsewhereIsRefusedWithoutVerifiedTls() {
        for (String url : new String[] {
                "jdbc:postgresql://dbhost:5432/lexavault",
                "jdbc:postgresql://10.0.0.5/lexavault",
                "jdbc:postgresql://dbhost/lexavault?sslmode=require",
                "jdbc:postgresql://dbhost/lexavault?sslmode=verify-ca",
                "jdbc:postgresql://dbhost/lexavault?sslmode=prefer",
                "jdbc:postgresql://dbhost/lexavault?ssl=true",
                "jdbc:postgresql://localhost:5432,dbhost:5432/lexavault",
                "jdbc:postgresql://localhost.attacker.example/lexavault",
                "jdbc:postgresql://127.0.0.1.attacker.example/lexavault"}) {
            assertFalse(DatabaseTlsCheck.problem(url).isEmpty(), url);
        }
    }

    @Test
    void aDatabaseElsewhereIsAcceptedWithVerifiedTls() {
        assertTrue(DatabaseTlsCheck.problem("jdbc:postgresql://dbhost:5432/lexavault?sslmode=verify-full").isEmpty());
        assertTrue(DatabaseTlsCheck.problem(
                "jdbc:postgresql://db1:5432,db2:5432/lexavault?targetServerType=primary&sslmode=VERIFY-FULL")
                .isEmpty());
    }

    @Test
    void theLastSslmodeIsTheOneTheDriverUses() {
        assertFalse(DatabaseTlsCheck.problem(
                "jdbc:postgresql://dbhost/lexavault?sslmode=verify-full&sslmode=disable").isEmpty());
        assertTrue(DatabaseTlsCheck.problem(
                "jdbc:postgresql://dbhost/lexavault?sslmode=disable&sslmode=verify-full").isEmpty());
    }

    @Test
    void verifiedTlsCannotBeUndoneByAnotherWayToCheckTheServer() {
        for (String parameter : new String[] {
                "sslfactory=org.postgresql.ssl.NonValidatingFactory", "sslhostnameverifier=com.example.AnyName",
                "SSLFACTORY=x"}) {
            assertFalse(DatabaseTlsCheck.problem("jdbc:postgresql://dbhost/lexavault?sslmode=verify-full&" + parameter)
                    .isEmpty(), parameter);
            assertFalse(DatabaseTlsCheck.problem("jdbc:postgresql://localhost/lexavault?" + parameter).isEmpty(),
                    parameter);
        }
        for (String property : new String[] {"sslfactory", "sslhostnameverifier"}) {
            MockEnvironment environment = new MockEnvironment()
                    .withProperty("spring.datasource.url", "jdbc:postgresql://dbhost/lexavault?sslmode=verify-full")
                    .withProperty("spring.datasource.hikari.data-source-properties." + property, "x");
            assertThrows(IllegalStateException.class, () -> DatabaseTlsCheck.check(environment), property);
        }
    }

    @Test
    void anAddressThatCannotBeReadIsRefused() {
        assertFalse(DatabaseTlsCheck.problem("jdbc:postgresql://").isEmpty());
        assertFalse(DatabaseTlsCheck.problem("jdbc:p6spy:postgresql://dbhost/lexavault").isEmpty());
        assertFalse(DatabaseTlsCheck.problem("jdbc:postgresql://dbhost:5432,/lexavault").isEmpty());
    }

    @Test
    void theRefusalNamesWhatToSetAndNeverRepeatsTheAddress() {
        String message = DatabaseTlsCheck.problem("jdbc:postgresql://secret-host.internal/lexavault").orElseThrow();
        assertTrue(message.contains("sslmode=verify-full"), message);
        assertFalse(message.contains("secret-host"), message);
    }

    @Test
    void theAppDoesNotStartOnARemoteDatabaseWithoutVerifiedTls() {
        MockEnvironment remote = new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:postgresql://dbhost/lexavault");
        IllegalStateException refused =
                assertThrows(IllegalStateException.class, () -> DatabaseTlsCheck.check(remote));
        assertTrue(refused.getMessage().contains("spring.datasource.url"), refused.getMessage());

        assertDoesNotThrow(() -> DatabaseTlsCheck.check(new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:postgresql://dbhost/lexavault?sslmode=verify-full")));
        assertDoesNotThrow(() -> DatabaseTlsCheck.check(new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:postgresql://localhost:5432/securedoc")));
    }

    @Test
    void anAppWithNoDatabaseAddressIsLeftToItsOwnStartCheck() {
        assertDoesNotThrow(() -> DatabaseTlsCheck.check(new MockEnvironment()));
    }
}
