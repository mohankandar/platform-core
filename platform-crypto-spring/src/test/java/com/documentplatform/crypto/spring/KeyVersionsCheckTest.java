package com.documentplatform.crypto.spring;

import com.documentplatform.crypto.CryptoError;
import com.documentplatform.crypto.CustomerId;
import com.documentplatform.crypto.KeyScope;
import com.documentplatform.crypto.KeyService;
import com.documentplatform.crypto.testkit.InMemoryKeyService;
import com.documentplatform.crypto.versions.KeyVersionsInUse;
import com.documentplatform.monitoring.CheckState;
import com.documentplatform.monitoring.DependencyCheck;
import com.documentplatform.monitoring.Verdict;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The daily key versions check, from the app's KeyVersionsInUse beans, when monitoring is on the classpath. */
class KeyVersionsCheckTest {

    static final CustomerId CUSTOMER = CustomerId.fromTenantId("TEN-TEST-0001");
    static final KeyScope CK = KeyScope.customer(CUSTOMER);

    private final InMemoryKeyService keys = new InMemoryKeyService();

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CryptoAutoConfiguration.class))
            .withBean(KeyService.class, () -> keys)
            .withPropertyValues("platform.licensing.tenant-id=TEN-TEST-0001");

    KeyVersionsCheckTest() {
        keys.createKeys(CUSTOMER);
        keys.rotate(CK);
    }

    private static KeyVersionsInUse store(int oldest) {
        return new KeyVersionsInUse() {
            public String name() {
                return "case-fields";
            }

            public Report report() {
                return new Report(List.of(new InUse(CK, oldest, 4)), 0);
            }
        };
    }

    private static DependencyCheck check(org.springframework.context.ApplicationContext c) {
        return c.getBeansOfType(DependencyCheck.class).values().stream()
                .filter(d -> d.name().equals("key-versions")).findFirst().orElseThrow();
    }

    @Test
    void dailyNeverRequiredAtStartWorkingWhileEverythingOpens() {
        runner.withBean(KeyVersionsInUse.class, () -> store(1)).run(c -> {
            DependencyCheck d = check(c);
            assertEquals(Duration.ofHours(24), d.every());
            assertFalse(d.requiredAtStartup());
            assertEquals(CheckState.WORKING, d.check().state());
        });
    }

    @Test
    void downWhenAVersionInUseWasSwitchedOff() {
        keys.setLowestUsable(CUSTOMER, 2);
        runner.withBean(KeyVersionsInUse.class, () -> store(1)).run(c -> {
            Verdict v = check(c).check();
            assertEquals(CheckState.DOWN, v.state());
            assertEquals(CryptoError.CRYPTO_KEY_VERSION_CUT_OFF, v.code());
            assertEquals("case-fields", v.details().get("store"));
        });
    }

    @Test
    void noStoresNoCheck() {
        runner.run(c -> assertTrue(c.getBeansOfType(DependencyCheck.class).values().stream()
                .noneMatch(d -> d.name().equals("key-versions"))));
    }
}
