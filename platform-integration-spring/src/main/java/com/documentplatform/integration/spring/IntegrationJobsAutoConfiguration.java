package com.documentplatform.integration.spring;

import com.documentplatform.integration.callback.Callbacks;
import com.documentplatform.integration.credential.IntegrationCredentials;
import com.documentplatform.jobs.Job;
import com.documentplatform.jobs.JobRunner;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

import java.time.Clock;
import java.time.Duration;

/**
 * With platform-jobs-spring in the app, the integrations' background work runs as its jobs instead of the
 * {@link IntegrationWorker}: {@code integration.callbacks} (every instance, paused by the work gate's {@code erase-log}
 * and {@code licence} conditions), {@code integration.credentials} (one instance) and {@code integration.purge} (one
 * instance, daily). Each runs every {@code platform.integration.worker.every} unless
 * {@code platform.jobs.jobs[<name>].every} says otherwise; {@code worker.enabled=false} makes none. Without a running
 * job runner ({@code platform.jobs.enabled=false}) the worker runs as before.
 */
@AutoConfiguration(after = IntegrationAutoConfiguration.class, afterName = IntegrationJobsAutoConfiguration.JOBS)
@ConditionalOnClass(name = IntegrationJobsAutoConfiguration.JOBS)
@ConditionalOnProperty(prefix = IntegrationProperties.PREFIX, name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class IntegrationJobsAutoConfiguration {

    /** platform-jobs-spring's auto-configuration: its presence decides between the jobs and the worker. */
    static final String JOBS = "com.documentplatform.jobs.spring.JobsAutoConfiguration";

    @Bean
    @ConditionalOnBean({Callbacks.class, JobRunner.class})
    @ConditionalOnProperty(prefix = IntegrationProperties.PREFIX, name = "worker.enabled", havingValue = "true",
            matchIfMissing = true)
    Job integrationCallbacksJob(Callbacks callbacks, IntegrationProperties properties) {
        return new IntegrationJobs.CallbacksDue(callbacks, every(properties));
    }

    @Bean
    @ConditionalOnBean({Callbacks.class, JobRunner.class})
    @ConditionalOnProperty(prefix = IntegrationProperties.PREFIX, name = "worker.enabled", havingValue = "true",
            matchIfMissing = true)
    Job integrationPurgeJob(Callbacks callbacks, IntegrationProperties properties) {
        return new IntegrationJobs.CallbackPurge(callbacks, properties.getCallbacks().getKeepFinished());
    }

    @Bean
    @ConditionalOnBean({IntegrationCredentials.class, JobRunner.class})
    @ConditionalOnProperty(prefix = IntegrationProperties.PREFIX, name = "worker.enabled", havingValue = "true",
            matchIfMissing = true)
    Job integrationCredentialsJob(IntegrationCredentials credentials, IntegrationProperties properties,
                                  ObjectProvider<Clock> clock) {
        return new IntegrationJobs.CredentialSwitches(credentials, every(properties),
                clock.getIfAvailable(Clock::systemUTC));
    }

    /** The jobs are switched off ({@code platform.jobs.enabled=false}): the worker does the work, as without them. */
    @Bean
    @ConditionalOnMissingBean({JobRunner.class, IntegrationWorker.class})
    @ConditionalOnProperty(prefix = IntegrationProperties.PREFIX, name = "worker.enabled", havingValue = "true",
            matchIfMissing = true)
    IntegrationWorker integrationWorker(ObjectProvider<Callbacks> callbacks,
                                        ObjectProvider<IntegrationCredentials> credentials,
                                        IntegrationProperties properties, ObjectProvider<Clock> clock) {
        return IntegrationAutoConfiguration.worker(callbacks, credentials, properties, clock);
    }

    private static Duration every(IntegrationProperties properties) {
        Duration every = properties.getWorker().getEvery();
        if (every == null || every.compareTo(Duration.ofSeconds(1)) < 0) {
            throw new IntegrationConfigException(java.util.List.of(IntegrationProperties.PREFIX
                    + ".worker.every: at least 1s"));
        }
        return every;
    }
}
