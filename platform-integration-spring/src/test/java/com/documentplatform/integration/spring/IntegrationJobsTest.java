package com.documentplatform.integration.spring;

import com.documentplatform.integration.IntegrationCode;
import com.documentplatform.integration.callback.CallbackEntry;
import com.documentplatform.integration.callback.CallbackOutbox;
import com.documentplatform.integration.callback.Callbacks;
import com.documentplatform.integration.config.Endpoint;
import com.documentplatform.integration.config.IntegrationConfig;
import com.documentplatform.integration.config.SignIn;
import com.documentplatform.integration.credential.CredentialStore;
import com.documentplatform.integration.store.IntegrationAudit;
import com.documentplatform.integration.store.IntegrationConfigs;
import com.documentplatform.integration.store.IntegrationStore;
import com.documentplatform.integration.store.StoredIntegration;
import com.documentplatform.integration.testkit.InMemoryCallbackOutbox;
import com.documentplatform.integration.testkit.InMemoryCredentialStore;
import com.documentplatform.integration.testkit.InMemoryIntegrationStore;
import com.documentplatform.jobs.Job;
import com.documentplatform.jobs.JobLeases;
import com.documentplatform.jobs.WorkGate;
import com.documentplatform.jobs.spring.JobsAutoConfiguration;
import com.documentplatform.jobs.testkit.InMemoryJobLeases;
import com.documentplatform.jobs.testkit.ManualGate;
import com.documentplatform.notifications.inmemory.InMemorySecretResolver;
import com.documentplatform.notifications.secret.SecretRef;
import com.documentplatform.notifications.secret.SecretResolver;
import com.documentplatform.outbound.spring.OutboundAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * With platform-jobs-spring, the integrations' background work runs as jobs and the callbacks pause while the work
 * gate's erase-log or licence condition is closed; without it, the worker runs as before.
 */
class IntegrationJobsTest {

    static final UUID ENTITY = UUID.fromString("f37edbed-e772-5553-adf3-cef5c4d8d511");

    private static ApplicationContextRunner runner() {
        return app(new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OutboundAutoConfiguration.class,
                        IntegrationAutoConfiguration.class, IntegrationJobsAutoConfiguration.class,
                        JobsAutoConfiguration.class))
                // The gate's answers are not kept, so a condition that opens is seen at the next run.
                .withPropertyValues("platform.jobs.gate-cache=0s"));
    }

    /** The app's beans; one-second runs. */
    private static ApplicationContextRunner app(ApplicationContextRunner r) {
        return r.withPropertyValues("platform.outbound.installation=ON_PREMISES",
                        "platform.integration.worker.every=1s")
                .withBean(SecretResolver.class, InMemorySecretResolver::new)
                .withBean(IntegrationAudit.class, () -> IntegrationAudit.NONE)
                .withBean(IntegrationStore.class, InMemoryIntegrationStore::new)
                .withBean(CallbackOutbox.class, InMemoryCallbackOutbox::new)
                .withBean(CredentialStore.class, InMemoryCredentialStore::new)
                .withBean(JobLeases.class, InMemoryJobLeases::new);
    }

    /** A callback waiting: its secret is missing, so a delivery attempt is recorded and it stays pending. */
    private static UUID waiting(ApplicationContext ctx) {
        IntegrationConfigs configs = ctx.getBean(IntegrationConfigs.class);
        StoredIntegration hooks = configs.create(IntegrationConfig.callback(ENTITY, "PRODUCT_A", "Hooks",
                Endpoint.of("https://hooks.example/cases"), new SignIn.None(),
                SecretRef.of("int/" + ENTITY + "/hooks")), "it-admin");
        return ctx.getBean(Callbacks.class).enqueue(hooks.id(), "{\"case\":\"C-1\"}");
    }

    private static int attempts(ApplicationContext ctx, UUID id) {
        return ctx.getBean(Callbacks.class).find(id).map(CallbackEntry::attempts).orElseThrow();
    }

    private static boolean within(Duration d, BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + d.toNanos();
        while (System.nanoTime() < end) {
            if (done.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return done.getAsBoolean();
    }

    @Test
    void withPlatformJobsTheWorkRunsAsJobsInsteadOfTheWorker() {
        runner().run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            assertTrue(ctx.getBeansOfType(IntegrationWorker.class).isEmpty(), "no worker beside the jobs");
            Map<String, Job> jobs = new TreeMap<>();
            ctx.getBeansOfType(Job.class).values().forEach(j -> jobs.put(j.name(), j));
            assertEquals(Set.of("integration.callbacks", "integration.credentials", "integration.purge"),
                    jobs.keySet());
            Job callbacks = jobs.get("integration.callbacks");
            assertEquals(Job.Scope.EVERY_INSTANCE, callbacks.scope(), "row claims share the work");
            assertEquals(Set.of("erase-log", "licence"), callbacks.gatedBy());
            assertEquals(Duration.ofSeconds(1), callbacks.every());
            assertEquals(Job.Scope.ONE_INSTANCE, jobs.get("integration.credentials").scope());
            assertEquals(Set.of(), jobs.get("integration.credentials").gatedBy());
            assertEquals(Job.Scope.ONE_INSTANCE, jobs.get("integration.purge").scope());
            assertEquals(Set.of(), jobs.get("integration.purge").gatedBy(), "a purge is never held back");
            assertEquals(Duration.ofDays(1), jobs.get("integration.purge").every());

            UUID id = waiting(ctx);
            assertTrue(within(Duration.ofSeconds(10), () -> attempts(ctx, id) >= 1), "the job tried it");
            CallbackEntry entry = ctx.getBean(Callbacks.class).find(id).orElseThrow();
            assertEquals("INT_SECRET_NOT_FOUND", entry.lastCode());
        });
    }

    @Test
    void aClosedEraseLogConditionPausesTheCallbacksUntilItOpens() {
        ManualGate eraseLog = new ManualGate("erase-log");
        eraseLog.close(IntegrationCode.INT_TIMEOUT, "RESTORE_TEST");
        runner().withBean("eraseLogCondition", WorkGate.Condition.class, () -> eraseLog).run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            UUID id = waiting(ctx);
            assertFalse(within(Duration.ofSeconds(3), () -> attempts(ctx, id) > 0), "nothing sent while closed");
            eraseLog.open();
            assertTrue(within(Duration.ofSeconds(10), () -> attempts(ctx, id) >= 1), "sent once it opens");
        });
    }

    @Test
    void aConditionTheCallbacksAreNotGatedByLeavesThemRunning() {
        ManualGate other = new ManualGate("app-intake");
        other.close(IntegrationCode.INT_TIMEOUT, "APP_TEST");
        runner().withBean("appCondition", WorkGate.Condition.class, () -> other).run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            UUID id = waiting(ctx);
            assertTrue(within(Duration.ofSeconds(10), () -> attempts(ctx, id) >= 1));
        });
    }

    @Test
    void withoutPlatformJobsTheWorkerRunsAsBefore() {
        app(new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(OutboundAutoConfiguration.class,
                IntegrationAutoConfiguration.class, IntegrationJobsAutoConfiguration.class)))
                .withClassLoader(new FilteredClassLoader("com.documentplatform.jobs.spring")).run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            assertEquals(1, ctx.getBeansOfType(IntegrationWorker.class).size());
            assertTrue(ctx.getBeansOfType(Job.class).isEmpty());
        });
    }

    @Test
    void withTheJobsSwitchedOffTheWorkerRunsAsBefore() {
        runner().withPropertyValues("platform.jobs.enabled=false").run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            assertEquals(1, ctx.getBeansOfType(IntegrationWorker.class).size());
            assertTrue(ctx.getBeansOfType(Job.class).isEmpty());
            UUID id = waiting(ctx);
            assertTrue(within(Duration.ofSeconds(10), () -> attempts(ctx, id) >= 1), "the worker tried it");
        });
    }

    @Test
    void workerEnabledFalseMakesNeitherJobsNorTheWorker() {
        runner().withPropertyValues("platform.integration.worker.enabled=false").run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            assertTrue(ctx.getBeansOfType(IntegrationWorker.class).isEmpty());
            assertTrue(ctx.getBeansOfType(Job.class).isEmpty());
        });
    }
}
