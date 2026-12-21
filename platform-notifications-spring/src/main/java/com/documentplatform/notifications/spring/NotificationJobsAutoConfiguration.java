package com.documentplatform.notifications.spring;

import com.documentplatform.jobs.Job;
import com.documentplatform.jobs.JobContext;
import com.documentplatform.jobs.JobRunner;
import com.documentplatform.jobs.WorkGate;
import com.documentplatform.notifications.Notifier;
import com.documentplatform.notifications.approval.Approvals;
import com.documentplatform.notifications.spring.internal.NotificationsConfig;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * With platform-jobs-spring in the app, the notifications' tick runs as the job {@code notifications.tick} instead of
 * its own thread: on every instance, every {@code platform.notifications.tick-interval} as before, paused while the
 * work gate's {@code erase-log} condition is closed. The sender stays its own thread, woken by every publish, and sends
 * no batch while that condition is closed: nothing goes out from a restored database before the erase replay. The
 * tick keeps the approvals' housekeeping in the same order as before (old requests purged before the expired ones are
 * told). Without a running job runner ({@code platform.jobs.enabled=false}) nothing here applies: the tick keeps its
 * own thread and the sender is not gated. Ordered before the notifications' own configuration, whose workers back off.
 */
@AutoConfiguration(before = NotificationsAutoConfiguration.class, afterName = NotificationJobsAutoConfiguration.JOBS)
@ConditionalOnClass(name = NotificationJobsAutoConfiguration.JOBS)
@ConditionalOnProperty(prefix = NotificationsProperties.PREFIX, name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class NotificationJobsAutoConfiguration {

    /** platform-jobs-spring's auto-configuration: its presence decides between the job and the tick thread. */
    static final String JOBS = "com.documentplatform.jobs.spring.JobsAutoConfiguration";

    /** The work-gate conditions that hold the notifications back. */
    static final Set<String> GATE = Set.of("erase-log");

    @Bean
    @ConditionalOnBean({JobRunner.class, WorkGate.class})
    @ConditionalOnMissingBean
    NotificationWorkers notificationWorkers(Notifier notifier, SenderSignal signal, NotificationsConfig config,
                                            ObjectProvider<Approvals> approvals, ObjectProvider<WorkGate> gate) {
        // The gate is looked up at the first batch: it is built from every job, the tick among them.
        AtomicReference<WorkGate> ours = new AtomicReference<>();
        return new NotificationWorkers(notifier, signal, Clock.systemUTC(), config.tickInterval(),
                config.pollInterval(), approvals.getIfUnique(), config.retention(), false,
                () -> ours.updateAndGet(g -> g != null ? g : gate.getObject().only(GATE)).check().open());
    }

    @Bean
    @ConditionalOnBean({JobRunner.class, WorkGate.class})
    Job notificationsTickJob(NotificationWorkers workers) {
        return new Tick(workers);
    }

    /** {@code notifications.tick}: due condition alerts and summaries into the outbox, approvals' housekeeping. */
    static final class Tick implements Job {
        private final NotificationWorkers workers;

        Tick(NotificationWorkers workers) {
            this.workers = workers;
        }

        @Override
        public String name() {
            return "notifications.tick";
        }

        @Override
        public Duration every() {
            return workers.tickInterval();
        }

        @Override
        public Scope scope() {
            return Scope.EVERY_INSTANCE;
        }

        @Override
        public Set<String> gatedBy() {
            return GATE;
        }

        @Override
        public void run(JobContext context) {
            if (!workers.ownTick()) {
                workers.tick();
            }
        }
    }
}
