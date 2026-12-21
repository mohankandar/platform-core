package com.documentplatform.integration.spring;

import com.documentplatform.integration.callback.Callbacks;
import com.documentplatform.integration.credential.IntegrationCredentials;
import com.documentplatform.jobs.Job;
import com.documentplatform.jobs.JobContext;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;

/**
 * The integrations' background work as platform-jobs jobs, in place of {@link IntegrationWorker} when the app has
 * platform-jobs-spring: the same work, now held back by the work gate where it starts new work.
 */
final class IntegrationJobs {

    /** The work-gate conditions that hold the callbacks back: a restored database, and a licence past its grace. */
    static final Set<String> CALLBACK_GATE = Set.of("erase-log", "licence");

    private IntegrationJobs() {
    }

    /**
     * {@code integration.callbacks}: the callbacks that are due, in batches of {@link IntegrationWorker#BATCH} (at most
     * 20 a run), on every instance; the outbox's row claims share the work. Paused while the gate is closed, checked
     * again between batches.
     */
    static final class CallbacksDue implements Job {
        private final Callbacks callbacks;
        private final Duration every;

        CallbacksDue(Callbacks callbacks, Duration every) {
            this.callbacks = Objects.requireNonNull(callbacks, "callbacks");
            this.every = every;
        }

        @Override
        public String name() {
            return "integration.callbacks";
        }

        @Override
        public Duration every() {
            return every;
        }

        @Override
        public Scope scope() {
            return Scope.EVERY_INSTANCE;
        }

        @Override
        public Set<String> gatedBy() {
            return CALLBACK_GATE;
        }

        @Override
        public void run(JobContext context) {
            for (int i = 0; i < 20; i++) {
                if (i > 0 && (!context.stillHeld() || !context.gate().check().open())) return;
                if (callbacks.deliverDue(IntegrationWorker.BATCH) < IntegrationWorker.BATCH) return;
            }
        }
    }

    /**
     * {@code integration.credentials}: the client certificates whose switch time came, on one instance at a time
     * (numbered changes keep a second one harmless). Not gated: it starts no new work.
     */
    static final class CredentialSwitches implements Job {
        private final IntegrationCredentials credentials;
        private final Duration every;
        private final Clock clock;

        CredentialSwitches(IntegrationCredentials credentials, Duration every, Clock clock) {
            this.credentials = Objects.requireNonNull(credentials, "credentials");
            this.every = every;
            this.clock = clock;
        }

        @Override
        public String name() {
            return "integration.credentials";
        }

        @Override
        public Duration every() {
            return every;
        }

        @Override
        public Set<String> gatedBy() {
            return Set.of();
        }

        @Override
        public void run(JobContext context) {
            credentials.switchDue(clock.instant());
        }
    }

    /** {@code integration.purge}: once a day, the finished callbacks older than the keep time, on one instance. */
    static final class CallbackPurge implements Job {
        private static final System.Logger LOG = System.getLogger(IntegrationJobs.class.getName());

        private final Callbacks callbacks;
        private final Duration keepFinished;

        CallbackPurge(Callbacks callbacks, Duration keepFinished) {
            this.callbacks = Objects.requireNonNull(callbacks, "callbacks");
            this.keepFinished = keepFinished;
        }

        @Override
        public String name() {
            return "integration.purge";
        }

        @Override
        public Duration every() {
            return Duration.ofDays(1);
        }

        @Override
        public Set<String> gatedBy() {
            return Set.of();
        }

        @Override
        public void run(JobContext context) {
            int n = callbacks.purge(keepFinished);
            if (n > 0) LOG.log(System.Logger.Level.INFO, "Integration purge: {0} finished callback(s) purged", n);
        }
    }
}
