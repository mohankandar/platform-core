package com.documentplatform.integration.spring;

import com.documentplatform.integration.callback.Callbacks;
import com.documentplatform.integration.credential.IntegrationCredentials;
import com.documentplatform.jobs.Job;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

import java.time.Clock;
import java.time.Duration;

/**
 * With platform-jobs-spring in the app, the integrations' background work runs as its jobs instead of the
 * {@link IntegrationWorker}: {@code integration.callbacks} (every instance, paused by the work gate's {@code erase-log}
 * and {@code licence} conditions), {@code integration.credentials} (one instance) and {@code integration.purge} (one
 * instance, daily). Each runs every {@code platform.integration.worker.every} unless
 * {@code platform.jobs.jobs[<name>].every} says otherwise; {@code worker.enabled=false} makes none.
 */
@AutoConfiguration(after = IntegrationAutoConfiguration.class)
@ConditionalOnClass(name = IntegrationJobsAutoConfiguration.JOBS)
@ConditionalOnProperty(prefix = IntegrationProperties.PREFIX, name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class IntegrationJobsAutoConfiguration {

    /** platform-jobs-spring's auto-configuration: its presence decides between the jobs and the worker. */
    static final String JOBS = "com.documentplatform.jobs.spring.JobsAutoConfiguration";

    @Bean
    @ConditionalOnBean(Callbacks.class)
    @ConditionalOnProperty(prefix = IntegrationProperties.PREFIX, name = "worker.enabled", havingValue = "true",
            matchIfMissing = true)
    Job integrationCallbacksJob(Callbacks callbacks, IntegrationProperties properties) {
        return new IntegrationJobs.CallbacksDue(callbacks, every(properties));
    }

    @Bean
    @ConditionalOnBean(Callbacks.class)
    @ConditionalOnProperty(prefix = IntegrationProperties.PREFIX, name = "worker.enabled", havingValue = "true",
            matchIfMissing = true)
    Job integrationPurgeJob(Callbacks callbacks, IntegrationProperties properties) {
        return new IntegrationJobs.CallbackPurge(callbacks, properties.getCallbacks().getKeepFinished());
    }

    @Bean
    @ConditionalOnBean(IntegrationCredentials.class)
    @ConditionalOnProperty(prefix = IntegrationProperties.PREFIX, name = "worker.enabled", havingValue = "true",
            matchIfMissing = true)
    Job integrationCredentialsJob(IntegrationCredentials credentials, IntegrationProperties properties,
                                  ObjectProvider<Clock> clock) {
        return new IntegrationJobs.CredentialSwitches(credentials, every(properties),
                clock.getIfAvailable(Clock::systemUTC));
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
