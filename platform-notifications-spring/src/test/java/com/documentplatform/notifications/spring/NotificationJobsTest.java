package com.documentplatform.notifications.spring;

import com.documentplatform.jobs.Job;
import com.documentplatform.jobs.JobCode;
import com.documentplatform.jobs.JobLeases;
import com.documentplatform.jobs.WorkGate;
import com.documentplatform.jobs.spring.JobsAutoConfiguration;
import com.documentplatform.jobs.testkit.InMemoryJobLeases;
import com.documentplatform.jobs.testkit.ManualGate;
import com.documentplatform.notifications.NotificationEvent;
import com.documentplatform.notifications.NotificationSettings;
import com.documentplatform.notifications.Notifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;

import javax.sql.DataSource;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static com.documentplatform.notifications.spring.TestApp.TENANT;
import static com.documentplatform.notifications.spring.TestApp.approval;
import static org.junit.jupiter.api.Assertions.*;

/**
 * With platform-jobs-spring, the notifications' tick is the job {@code notifications.tick} and the sender sends nothing
 * while the work gate's erase-log condition is closed; without it, or with the jobs switched off, the tick keeps its
 * own thread as before.
 */
class NotificationJobsTest {

    /** A "mail server" that takes the connection and never says a word: each connection is one send begun. */
    private final ServerSocket silent;
    private final List<Socket> held = new CopyOnWriteArrayList<>();
    private final AtomicInteger connections = new AtomicInteger();

    NotificationJobsTest() throws IOException {
        silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            while (!silent.isClosed()) {
                try {
                    held.add(silent.accept());
                    connections.incrementAndGet();
                } catch (IOException closed) {
                    return;
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    @AfterEach
    void close() throws IOException {
        silent.close();
        for (Socket s : held) {
            s.close();
        }
    }

    private ApplicationContextRunner app(ApplicationContextRunner r) {
        return r.withUserConfiguration(TestApp.Beans.class)
                .withBean(DataSource.class, () -> Db.migrated().owner)
                .withBean(JobLeases.class, InMemoryJobLeases::new)
                .withPropertyValues(
                        "platform.notifications.mail.host=127.0.0.1",
                        "platform.notifications.mail.port=" + silent.getLocalPort(),
                        "platform.notifications.mail.security=none",
                        "platform.notifications.mail.from-address=notifications@customer.example",
                        "platform.notifications.mail.read-timeout=30s",
                        "platform.notifications.tick-interval=1s",
                        "platform.notifications.sender.poll-interval=1s",
                        // The gate's answers are not kept, so a condition that opens is seen at once.
                        "platform.jobs.gate-cache=0s");
    }

    private ApplicationContextRunner withJobs() {
        return app(new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(
                NotificationsAutoConfiguration.class, NotificationJobsAutoConfiguration.class,
                JobsAutoConfiguration.class)));
    }

    private static boolean within(Duration d, BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + d.toNanos();
        while (System.nanoTime() < end) {
            if (done.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return done.getAsBoolean();
    }

    private static boolean tickThread() {
        return Thread.getAllStackTraces().keySet().stream()
                .anyMatch(t -> t.isAlive() && t.getName().equals("platform-notifications-tick"));
    }

    private static Map<String, Job> jobs(ApplicationContext ctx) {
        Map<String, Job> jobs = new java.util.TreeMap<>();
        ctx.getBeansOfType(Job.class).values().forEach(j -> jobs.put(j.name(), j));
        return jobs;
    }

    /** A condition alert: queued only by the tick (its timing is one second), then sent by the sender. */
    private static void storeDown(ApplicationContext ctx) {
        ctx.getBean(Notifier.class).conditionFailing(NotificationEvent.builder(TestApp.STORE_DOWN, TENANT).build());
    }

    @Test
    void withPlatformJobsTheTickIsAJobAndTheAlertsStillGoOut() {
        withJobs().run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            Job tick = jobs(ctx).get("notifications.tick");
            assertNotNull(tick, "the tick job");
            assertEquals(Job.Scope.EVERY_INSTANCE, tick.scope(), "every instance ticks, as before");
            assertEquals(Set.of("erase-log"), tick.gatedBy());
            assertEquals(Duration.ofSeconds(1), tick.every(), "the tick interval");
            NotificationWorkers workers = ctx.getBean(NotificationWorkers.class);
            assertFalse(workers.ownTick());
            assertTrue(workers.isRunning(), "the sender runs");
            assertFalse(tickThread(), "no tick thread beside the job");

            ctx.getBean(NotificationSettings.class).connectChannels(TENANT, TestApp.tenant());
            storeDown(ctx);
            assertTrue(within(Duration.ofSeconds(15), () -> connections.get() >= 1),
                    "the job queued the alert and the sender began sending it");
        });
    }

    @Test
    void aClosedEraseLogConditionHoldsTheTickAndTheSenderUntilItOpens() {
        ManualGate eraseLog = new ManualGate("erase-log");
        eraseLog.close(JobCode.JOB_GATE_CLOSED, "RESTORE_TEST");
        withJobs().withBean("eraseLogCondition", WorkGate.Condition.class, () -> eraseLog).run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            ctx.getBean(NotificationSettings.class).connectChannels(TENANT, TestApp.tenant());
            ctx.getBean(Notifier.class).publish(approval("LN 1"));
            storeDown(ctx);
            assertFalse(within(Duration.ofSeconds(4), () -> connections.get() > 0), "nothing sent while closed");
            eraseLog.open();
            assertTrue(within(Duration.ofSeconds(15), () -> connections.get() >= 1), "sent once it opens");
        });
    }

    @Test
    void aConditionTheNotificationsAreNotGatedByLeavesThemSending() {
        ManualGate licence = new ManualGate("licence");
        licence.close(JobCode.JOB_GATE_CLOSED, "LICENCE_TEST");
        withJobs().withBean("licenceCondition", WorkGate.Condition.class, () -> licence).run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            ctx.getBean(NotificationSettings.class).connectChannels(TENANT, TestApp.tenant());
            ctx.getBean(Notifier.class).publish(approval("LN 1"));
            assertTrue(within(Duration.ofSeconds(15), () -> connections.get() >= 1),
                    "the licence notices themselves still go out");
        });
    }

    @Test
    void withTheJobsSwitchedOffTheTickKeepsItsThread() {
        withJobs().withPropertyValues("platform.jobs.enabled=false").run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            assertNull(jobs(ctx).get("notifications.tick"));
            NotificationWorkers workers = ctx.getBean(NotificationWorkers.class);
            assertTrue(workers.ownTick());
            assertTrue(workers.isRunning());
            assertTrue(tickThread(), "the tick thread runs");
        });
    }

    @Test
    void withoutPlatformJobsTheTickKeepsItsThread() {
        app(new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(
                NotificationsAutoConfiguration.class, NotificationJobsAutoConfiguration.class)))
                .withClassLoader(new FilteredClassLoader("com.documentplatform.jobs.spring")).run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            assertTrue(ctx.getBeansOfType(Job.class).isEmpty());
            NotificationWorkers workers = ctx.getBean(NotificationWorkers.class);
            assertTrue(workers.ownTick());
            assertTrue(tickThread(), "the tick thread runs");
        });
    }
}
