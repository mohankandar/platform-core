package com.documentplatform.crypto.spring;

import com.documentplatform.crypto.CryptoError;
import com.documentplatform.crypto.CustomerId;
import com.documentplatform.crypto.KeyScope;
import com.documentplatform.crypto.KeyScopes;
import com.documentplatform.crypto.KeyService;
import com.documentplatform.crypto.testkit.InMemoryKeyService;
import com.documentplatform.errors.HasPlatformCode;
import com.documentplatform.identity.EntityUuid;
import com.documentplatform.identity.inmemory.InMemoryIdentityStore;
import com.documentplatform.identity.store.EntityReadiness;
import com.documentplatform.identity.store.EntityStore;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** The entity keys switch: the key scopes, the readiness hook for activation, and the start-up check. */
class EntityKeysWiringTest {

    static final String TENANT = "TEN-TEST-0001";
    static final CustomerId CUSTOMER = CustomerId.fromTenantId(TENANT);
    static final String S1 = "ENT-TEST-0001";
    static final String S2 = "ENT-TEST-0002";
    static final UUID E1 = EntityUuid.fromSlotId(S1);
    static final UUID E2 = EntityUuid.fromSlotId(S2);

    private final InMemoryKeyService keys = new InMemoryKeyService();

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CryptoAutoConfiguration.class))
            .withBean(KeyService.class, () -> keys)
            .withPropertyValues("platform.licensing.tenant-id=" + TENANT);

    EntityKeysWiringTest() {
        keys.createKeys(CUSTOMER);
    }

    private static CryptoError codeOf(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof HasPlatformCode h && h.platformCode() instanceof CryptoError e) {
                return e;
            }
        }
        throw new AssertionError("no crypto code in " + t);
    }

    /** An identity store with S1 ACTIVE and S2 not activated. */
    private static EntityStore entities() {
        InMemoryIdentityStore store = new InMemoryIdentityStore(Clock.fixed(Instant.parse("2026-12-20T10:00:00Z"),
                ZoneOffset.UTC));
        store.saveCustomer(TENANT, "Test Customer");
        store.syncSlots(TENANT, List.of(S1, S2));
        store.activate(S1, "Alpha", "admin-1", Instant.parse("2026-12-20T10:00:00Z"));
        return store;
    }

    @Test
    void offByDefaultEverythingStaysUnderTheCustomersKey() {
        runner.withBean(EntityStore.class, EntityKeysWiringTest::entities).run(ctx -> {
            assertNull(ctx.getStartupFailure(), "no entity key is needed while off");
            assertEquals(KeyScope.customer(CUSTOMER), ctx.getBean(KeyScopes.class).forEntity(CUSTOMER, E1));
            assertEquals(Optional.empty(), ctx.getBean(EntityReadiness.class).notReady(E1));
        });
    }

    @Test
    void switchedOnNewDataGoesUnderTheEntitysKeyAndAnEntityWithoutItIsNotReady() {
        keys.createKeys(KeyScope.entity(CUSTOMER, E1));
        runner.withPropertyValues("platform.crypto.entity-keys.enabled=true").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertEquals(KeyScope.entity(CUSTOMER, E1), ctx.getBean(KeyScopes.class).forEntity(CUSTOMER, E1));
            EntityReadiness readiness = ctx.getBean(EntityReadiness.class);
            assertEquals(Optional.empty(), readiness.notReady(E1));
            String why = readiness.notReady(E2).orElseThrow();
            assertTrue(why.startsWith("CRYPTO_KEY_MISSING") && why.contains("setup apply"), why);

            keys.down(true);
            String down = readiness.notReady(E1).orElseThrow();
            assertTrue(down.startsWith("CRYPTO_KEY_SERVICE_UNREACHABLE"), "not ready while the key cannot be read: "
                    + down);
        });
    }

    @Test
    void switchedOnTheAppDoesNotStartWhileAnActiveEntityHasNoKey() {
        runner.withPropertyValues("platform.crypto.entity-keys.enabled=true")
                .withBean(EntityStore.class, EntityKeysWiringTest::entities).run(ctx -> {
                    assertNotNull(ctx.getStartupFailure());
                    assertEquals(CryptoError.CRYPTO_ENTITY_KEY_MISSING_AT_START, codeOf(ctx.getStartupFailure()));
                    assertTrue(ctx.getStartupFailure().getMessage().contains(S1), ctx.getStartupFailure().getMessage());
                });
        keys.createKeys(KeyScope.entity(CUSTOMER, E1));
        runner.withPropertyValues("platform.crypto.entity-keys.enabled=true")
                .withBean(EntityStore.class, EntityKeysWiringTest::entities)
                .run(ctx -> assertNull(ctx.getStartupFailure(), "only ACTIVE entities need their key at start"));
    }

    @Test
    void aKeyServiceOutageAtStartDoesNotStopTheApp() {
        keys.down(true);
        runner.withPropertyValues("platform.crypto.entity-keys.enabled=true")
                .withBean(EntityStore.class, EntityKeysWiringTest::entities)
                .run(ctx -> assertNull(ctx.getStartupFailure(), "the check refuses only a key that is missing"));
    }

    @Test
    void switchedOnWithAKeyServiceWithoutEntityKeysTheAppDoesNotStart() {
        KeyService plain = (KeyService) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{KeyService.class}, (proxy, m, args) -> {
                    if (m.isDefault()) {
                        return java.lang.reflect.InvocationHandler.invokeDefault(proxy, m, args);
                    }
                    try {
                        return m.invoke(keys, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(CryptoAutoConfiguration.class))
                .withBean(KeyService.class, () -> plain)
                .withPropertyValues("platform.licensing.tenant-id=" + TENANT, "platform.crypto.entity-keys.enabled=true")
                .run(ctx -> assertEquals(CryptoError.CRYPTO_ENTITY_KEYS_UNSUPPORTED, codeOf(ctx.getStartupFailure())));
    }

    /** Three ACTIVE entities. */
    private static EntityStore threeActive() {
        InMemoryIdentityStore store = new InMemoryIdentityStore(Clock.fixed(Instant.parse("2026-12-20T10:00:00Z"),
                ZoneOffset.UTC));
        store.saveCustomer(TENANT, "Test Customer");
        store.syncSlots(TENANT, List.of(S1, S2, "ENT-TEST-0003"));
        for (String slot : List.of(S1, S2, "ENT-TEST-0003")) {
            store.activate(slot, "Name " + slot, "admin-1", Instant.parse("2026-12-20T10:00:00Z"));
        }
        return store;
    }

    @Test
    void anOutageAtStartStopsTheCheckAtTheFirstEntityInsteadOfWaitingOnEach() {
        keys.down(true);
        int before = keys.calls();
        runner.withPropertyValues("platform.crypto.entity-keys.enabled=true")
                .withBean(EntityStore.class, EntityKeysWiringTest::threeActive)
                .run(ctx -> {
                    assertNull(ctx.getStartupFailure());
                    assertEquals(1, keys.calls() - before, "one call, not one timeout per entity");
                });
    }

    @Test
    void aStartUpRefusalReachesItAsAFailureAnalysisWithItsFix() {
        runner.withPropertyValues("platform.crypto.entity-keys.enabled=true")
                .withBean(EntityStore.class, EntityKeysWiringTest::entities).run(ctx -> {
                    org.springframework.boot.diagnostics.FailureAnalysis a =
                            new CryptoFailureAnalyzer().analyze(ctx.getStartupFailure());
                    assertNotNull(a, "analysed, not Boot's generic bean creation error");
                    assertTrue(a.getDescription().startsWith("CRYPTO_ENTITY_KEY_MISSING_AT_START"), a.getDescription());
                    assertTrue(a.getAction().contains("setup apply"), a.getAction());
                });
    }
}
