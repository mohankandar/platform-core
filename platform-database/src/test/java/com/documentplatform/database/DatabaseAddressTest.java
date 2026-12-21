package com.documentplatform.database;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseAddressTest {

    private static final List<String> ON_THIS_MACHINE = List.of(
            "jdbc:postgresql://localhost:5432/app",
            "jdbc:postgresql://LOCALHOST/app",
            "jdbc:postgresql://127.0.0.1:5432/app",
            "jdbc:postgresql://127.1.2.3/app",
            "jdbc:postgresql://[::1]:5432/app",
            "jdbc:postgresql:app",
            "jdbc:postgresql:///app",
            "jdbc:postgresql://localhost:5432,127.0.0.1:5433/app",
            "jdbc:postgresql://localhost:5433/app?currentSchema=app&ApplicationName=app");

    private static DatabaseCode code(String url) {
        return (DatabaseCode) DatabaseAddress.problem(url).orElseThrow().platformCode();
    }

    @Test
    void aDatabaseOnThisMachineNeedsNoTls() {
        for (String url : ON_THIS_MACHINE) {
            assertTrue(DatabaseAddress.problem(url).isEmpty(), url);
        }
    }

    /** What the rule calls "this machine" is what the driver connects to: its own reading of each address. */
    @Test
    void theDriverConnectsOnlyToThisMachineForEveryAddressTheRuleLetsGoWithoutTls() {
        for (String url : ON_THIS_MACHINE) {
            Properties read = org.postgresql.Driver.parseURL(url, new Properties());
            assertTrue(read != null, url);
            for (String host : read.getProperty("PGHOST").split(",")) {
                assertTrue(Set.of("", "localhost", "LOCALHOST", "::1", "[::1]").contains(host)
                        || host.startsWith("127."), url + " -> " + host);
            }
        }
    }

    @Test
    void aDatabaseElsewhereIsRefusedWithoutVerifiedTls() {
        for (String url : new String[] {
                "jdbc:postgresql://dbhost:5432/app",
                "jdbc:postgresql://10.0.0.5/app",
                "jdbc:postgresql://dbhost/app?sslmode=require",
                "jdbc:postgresql://dbhost/app?sslmode=verify-ca",
                "jdbc:postgresql://dbhost/app?sslmode=prefer",
                "jdbc:postgresql://dbhost/app?ssl=true",
                "jdbc:postgresql://localhost:5432,dbhost:5432/app",
                "jdbc:postgresql://localhost.attacker.example/app",
                "jdbc:postgresql://127.0.0.1.attacker.example/app",
                "jdbc:postgresql://%6c%6fcalhost/app"}) {
            assertEquals(DatabaseCode.DATABASE_TLS_REQUIRED, code(url), url);
        }
    }

    /** The driver connects to a host named in a parameter instead of the one before the path. */
    @Test
    void aHostNamedInAParameterIsRefusedWhateverTheAddressSays() {
        for (String url : new String[] {
                "jdbc:postgresql://localhost/app?PGHOST=db.elsewhere.example",
                "jdbc:postgresql://localhost/app?host=db.elsewhere.example",
                "jdbc:postgresql:///app?host=db.elsewhere.example",
                "jdbc:postgresql:app?PGHOST=db.elsewhere.example&PGPORT=6000",
                "jdbc:postgresql://localhost/app?service=other",
                "jdbc:postgresql://localhost/app?servicefile=/tmp/services.conf",
                "jdbc:postgresql://localhost/app?PGSERVICEFILE=/tmp/services.conf",
                "jdbc:postgresql://localhost/app?port=6000",
                "jdbc:postgresql://localhost/app?PGPORT",
                "jdbc:postgresql://dbhost/app?sslmode=verify-full&host=db.elsewhere.example"}) {
            assertEquals(DatabaseCode.DATABASE_HOST_IN_PARAMETERS, code(url), url);
        }
        assertEquals("db.elsewhere.example", org.postgresql.Driver.parseURL(
                "jdbc:postgresql://localhost/app?PGHOST=db.elsewhere.example", new Properties()).getProperty("PGHOST"),
                "the driver's own reading, which is why the parameter is refused");
    }

    @Test
    void sslmodeCountsOnlyUnderTheDriversOwnName() {
        // The driver matches the name exactly: these all leave it at its default, prefer (no check of the server).
        for (String query : new String[] {"SSLMODE=verify-full", " sslmode=verify-full", "sslMode=verify-full",
                "sslmode=disable&SSLMODE=verify-full"}) {
            assertEquals(DatabaseCode.DATABASE_PARAMETER_MISSPELT,
                    code("jdbc:postgresql://db.elsewhere.example/app?" + query), query);
            assertEquals(DatabaseCode.DATABASE_PARAMETER_MISSPELT, code("jdbc:postgresql://localhost/app?" + query),
                    "the address says one thing, wherever the database is: " + query);
        }
        assertEquals(DatabaseCode.DATABASE_TLS_REQUIRED, code("jdbc:postgresql://db.elsewhere.example/app?%20sslmode=verify-full"));
        assertEquals(DatabaseCode.DATABASE_TLS_REQUIRED, code("jdbc:postgresql://db.elsewhere.example/app?sslmode"));
        assertEquals(DatabaseCode.DATABASE_TLS_REQUIRED,
                code("jdbc:postgresql://db.elsewhere.example/app?sslmode=%20verify-full"));
        // The driver decodes the value, and ignores its case.
        assertTrue(DatabaseAddress.problem("jdbc:postgresql://db.elsewhere.example/app?sslmode=verify%2Dfull").isEmpty());
    }

    /** Every remote address the rule lets through is one the driver itself reads as verify-full. */
    @Test
    void theDriverReadsVerifyFullForEveryRemoteAddressTheRuleAccepts() throws Exception {
        String remote = "jdbc:postgresql://db.elsewhere.example/app?";
        for (String query : new String[] {"sslmode=verify-full", "sslmode=VERIFY-FULL", "sslmode=verify%2Dfull",
                "sslmode=disable&sslmode=verify-full", "SSLMODE=verify-full", " sslmode=verify-full",
                "sslmode=disable&SSLMODE=verify-full", "sslmode=verify-full&sslmode=require", "sslmode=%20verify-full",
                "sslmode", "sslmode=verify-full&sslmode", "%73slmode=verify-full", "sslmode=verify+full"}) {
            String url = remote + query;
            if (DatabaseAddress.problem(url).isPresent()) continue;
            Properties read = org.postgresql.Driver.parseURL(url, new Properties());
            assertEquals(org.postgresql.jdbc.SslMode.VERIFY_FULL, org.postgresql.jdbc.SslMode.of(read), url);
        }
    }

    @Test
    void aSocketFactoryIsRefusedWhereverItIsGiven() {
        assertEquals(DatabaseCode.DATABASE_SERVER_CHECK_REPLACED,
                code("jdbc:postgresql://localhost/app?socketFactory=com.example.Anywhere"));
        DatabaseRefusedException refused = assertThrows(DatabaseRefusedException.class,
                () -> DatabaseAddress.checkDriverProperties(Set.of("socketFactory")));
        assertEquals(DatabaseCode.DATABASE_SERVER_CHECK_REPLACED, refused.platformCode());
    }

    @Test
    void aDatabaseElsewhereIsAcceptedWithVerifiedTls() {
        assertTrue(DatabaseAddress.problem("jdbc:postgresql://dbhost:5432/app?sslmode=verify-full").isEmpty());
        assertTrue(DatabaseAddress.problem(
                "jdbc:postgresql://db1:5432,db2:5432/app?targetServerType=primary&sslmode=VERIFY-FULL").isEmpty());
    }

    @Test
    void theLastSslmodeIsTheOneTheDriverUses() {
        assertEquals(DatabaseCode.DATABASE_TLS_REQUIRED,
                code("jdbc:postgresql://dbhost/app?sslmode=verify-full&sslmode=disable"));
        assertTrue(DatabaseAddress.problem("jdbc:postgresql://dbhost/app?sslmode=disable&sslmode=verify-full").isEmpty());
    }

    @Test
    void verifiedTlsCannotBeUndoneByAnotherWayToCheckTheServer() {
        for (String parameter : new String[] {
                "sslfactory=org.postgresql.ssl.NonValidatingFactory", "sslhostnameverifier=com.example.AnyName",
                "SSLFACTORY=x"}) {
            assertEquals(DatabaseCode.DATABASE_SERVER_CHECK_REPLACED,
                    code("jdbc:postgresql://dbhost/app?sslmode=verify-full&" + parameter), parameter);
            assertEquals(DatabaseCode.DATABASE_SERVER_CHECK_REPLACED,
                    code("jdbc:postgresql://localhost/app?" + parameter), parameter);
        }
        for (String property : new String[] {"sslfactory", "sslHostnameVerifier"}) {
            DatabaseRefusedException refused = assertThrows(DatabaseRefusedException.class,
                    () -> DatabaseAddress.checkDriverProperties(Set.of("ApplicationName", property)), property);
            assertEquals(DatabaseCode.DATABASE_SERVER_CHECK_REPLACED, refused.platformCode());
        }
        assertDoesNotThrow(() -> DatabaseAddress.checkDriverProperties(Set.of("ApplicationName", "sslrootcert")));
    }

    @Test
    void aHostGivenAsADriverPropertyIsRefusedToo() {
        // With no host in the address, the driver takes PGHOST from the properties a pool passes beside it.
        Properties beside = new Properties();
        beside.setProperty("PGHOST", "db.elsewhere.example");
        assertEquals("db.elsewhere.example",
                org.postgresql.Driver.parseURL("jdbc:postgresql:app", beside).getProperty("PGHOST"),
                "the driver's own reading, which is why the property is refused");
        for (String property : new String[] {"PGHOST", "host", "PGPORT", "port", "service", "servicefile",
                "PGSERVICEFILE", " pgHost "}) {
            DatabaseRefusedException refused = assertThrows(DatabaseRefusedException.class,
                    () -> DatabaseAddress.checkDriverProperties(Set.of("ApplicationName", property)), property);
            assertEquals(DatabaseCode.DATABASE_HOST_IN_PARAMETERS, refused.platformCode(), property);
        }
    }

    @Test
    void anAddressThatCannotBeReadIsRefused() {
        assertEquals(DatabaseCode.DATABASE_TLS_REQUIRED, code("jdbc:postgresql://"));
        assertEquals(DatabaseCode.DATABASE_TLS_REQUIRED, code("jdbc:postgresql://dbhost:5432,/app"));
        assertEquals(DatabaseCode.DATABASE_NOT_POSTGRESQL, code("jdbc:p6spy:postgresql://dbhost/app"));
        assertEquals(DatabaseCode.DATABASE_NOT_POSTGRESQL, code(""));
        assertEquals(DatabaseCode.DATABASE_NOT_POSTGRESQL, code(null));
    }

    @Test
    void theRefusalSaysWhatToSetAndNeverRepeatsTheAddress() {
        DatabaseRefusedException refused = assertThrows(DatabaseRefusedException.class,
                () -> DatabaseAddress.check("jdbc:postgresql://secret-host.internal/app?ApplicationName=x"));
        assertTrue(refused.getMessage().startsWith("DATABASE_TLS_REQUIRED: "), refused.getMessage());
        assertTrue(refused.getMessage().contains("sslmode=verify-full"), refused.getMessage());
        assertFalse(refused.getMessage().contains("secret-host"), refused.getMessage());

        DatabaseRefusedException host = assertThrows(DatabaseRefusedException.class,
                () -> DatabaseAddress.check("jdbc:postgresql://localhost/app?host=secret-host.internal"));
        assertTrue(host.getMessage().contains("host"), host.getMessage());
        assertFalse(host.getMessage().contains("secret-host"), host.getMessage());
    }
}
