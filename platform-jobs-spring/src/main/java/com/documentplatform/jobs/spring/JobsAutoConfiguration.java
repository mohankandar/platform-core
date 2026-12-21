package com.documentplatform.jobs.spring;

import com.documentplatform.jobs.Job;
import com.documentplatform.jobs.JobCode;
import com.documentplatform.jobs.JobContext;
import com.documentplatform.jobs.JobException;
import com.documentplatform.jobs.JobLeases;
import com.documentplatform.jobs.JobRunner;
import com.documentplatform.jobs.WorkGate;
import com.documentplatform.jobs.jdbc.JobSchema;
import com.documentplatform.jobs.jdbc.PostgresJobLeases;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The job helpers in a Spring Boot app: one {@link JobRunner} for the app's {@link Job} beans, started after the
 * context and stopped before the DataSource closes; the lease store (the app's {@link JobLeases}, else Postgres on the
 * app's DataSource after {@link JobSchema#verify}; needed only when a job is one-instance); the {@link WorkGate} from the
 * erase guard, the licence and the app's {@link WorkGate.Condition} / {@link WorkGate.EntityCondition} beans; one
 * monitoring check per job; meters. Every bean backs off for the app's own.
 */
@AutoConfiguration(afterName = {"org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        "com.documentplatform.eraselog.spring.EraseLogAutoConfiguration",
        "com.documentplatform.licensing.spring.LicensingAutoConfiguration"})
@ConditionalOnProperty(prefix = JobsProperties.PREFIX, name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(JobsProperties.class)
public class JobsAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    WorkGate platformWorkGate(JobsProperties p, ListableBeanFactory beans, ObjectProvider<Job> jobs,
                              ObjectProvider<WorkGate.Condition> conditions,
                              ObjectProvider<WorkGate.EntityCondition> entityConditions, ObjectProvider<Clock> clock) {
        p.check(jobs.orderedStream().toList());
        List<WorkGate.Condition> all = new ArrayList<>();
        BuiltInConditions.add(all, beans);
        conditions.orderedStream().forEach(all::add);
        return WorkGate.of(all, entityConditions.orderedStream().toList(), p.getGateCache(),
                clock.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    @ConditionalOnMissingBean
    JobRunner platformJobRunner(JobsProperties p, ObjectProvider<Job> jobBeans, ObjectProvider<JobLeases> leases,
                                ObjectProvider<DataSource> dataSource, WorkGate gate, ObjectProvider<Clock> clock) {
        List<Job> all = jobBeans.orderedStream().toList();
        p.check(all);
        List<Job> jobs = new ArrayList<>();
        for (Job j : all) {
            JobsProperties.PerJob own = p.getJobs().get(j.name());
            if (own != null && !own.isEnabled()) continue;
            jobs.add(own != null && own.getEvery() != null ? new Every(j, own.getEvery()) : j);
        }
        JobLeases store = leases.getIfUnique();
        List<String> oneInstance = jobs.stream().filter(j -> j.scope() == Job.Scope.ONE_INSTANCE).map(Job::name).toList();
        if (store == null && !oneInstance.isEmpty()) {
            DataSource ds = dataSource.getIfUnique();
            if (ds == null) {
                throw new JobException(JobCode.JOB_SETTINGS_INVALID, "the one-instance jobs "
                        + String.join(", ", oneInstance) + " need the app's database (a DataSource bean) for their "
                        + "lease rows, or a JobLeases bean");
            }
            JobSchema.verify(ds);
            store = new PostgresJobLeases(ds);
        }
        return new JobRunner(jobs, store, gate,
                new JobRunner.Settings(p.instanceIdOrDefault(), p.getLease(), p.getStopGrace()),
                clock.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    SmartLifecycle platformJobRunnerLifecycle(JobRunner runner) {
        return new JobsLifecycle(runner);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "com.documentplatform.monitoring.DependencyCheck")
    static class WithMonitoring {

        @Bean
        static JobChecksRegistrar platformJobChecksRegistrar() {
            return new JobChecksRegistrar();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
    static class WithMeters {

        @Bean
        @ConditionalOnMissingBean
        JobMeters platformJobMeters(JobRunner runner) {
            return new JobMeters(runner);
        }
    }

    /** A job with the interval its setting gives. */
    private record Every(Job job, Duration every) implements Job {

        @Override
        public String name() {
            return job.name();
        }

        @Override
        public Scope scope() {
            return job.scope();
        }

        @Override
        public Set<String> gatedBy() {
            return job.gatedBy();
        }

        @Override
        public void run(JobContext context) throws Exception {
            job.run(context);
        }
    }

    /** Starts the runner after the context, stops it before the beans it uses are closed. */
    private static final class JobsLifecycle implements SmartLifecycle {
        private final JobRunner runner;
        private volatile boolean running;

        JobsLifecycle(JobRunner runner) {
            this.runner = runner;
        }

        @Override
        public void start() {
            runner.start();
            running = true;
        }

        @Override
        public void stop() {
            runner.stop();
            running = false;
        }

        @Override
        public boolean isRunning() {
            return running;
        }
    }
}
