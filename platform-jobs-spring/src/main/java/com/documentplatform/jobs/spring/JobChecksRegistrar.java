package com.documentplatform.jobs.spring;

import com.documentplatform.jobs.Job;
import com.documentplatform.jobs.JobRunner;
import com.documentplatform.jobs.monitoring.JobChecks;
import com.documentplatform.monitoring.DependencyCheck;
import com.documentplatform.monitoring.MonitoringCode;
import com.documentplatform.monitoring.Verdict;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.beans.factory.support.RootBeanDefinition;

import java.util.Map;

/**
 * One {@link DependencyCheck} bean per {@link Job} bean, named {@code jobCheck.<bean name>}, so the monitoring module
 * runs it like any check. A job switched off by its setting reports WORKING, "switched off".
 */
final class JobChecksRegistrar implements BeanDefinitionRegistryPostProcessor {

    @Override
    public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        if (!(registry instanceof ListableBeanFactory beans)) return;
        for (String jobBean : beans.getBeanNamesForType(Job.class, true, false)) {
            String name = "jobCheck." + jobBean;
            if (registry.containsBeanDefinition(name)) continue;
            registry.registerBeanDefinition(name, new RootBeanDefinition(DependencyCheck.class,
                    () -> new OneJob(beans, jobBean)));
        }
    }

    /** Looks up the job and the runner when first asked, so nothing is made early. */
    private static final class OneJob implements DependencyCheck {
        private final BeanFactory beans;
        private final String jobBean;
        private volatile String job;

        OneJob(BeanFactory beans, String jobBean) {
            this.beans = beans;
            this.jobBean = jobBean;
        }

        private String job() {
            String j = job;
            if (j == null) job = j = beans.getBean(jobBean, Job.class).name();
            return j;
        }

        @Override
        public String name() {
            return "job:" + job();
        }

        @Override
        public String group() {
            return "jobs";
        }

        @Override
        public Verdict check() throws Exception {
            JobRunner runner = beans.getBean(JobRunner.class);
            String j = job();
            if (runner.jobs().stream().noneMatch(x -> x.name().equals(j))) {
                return Verdict.working(MonitoringCode.MON_WORKING, Map.of("lastOutcome", "switched off"));
            }
            return JobChecks.of(runner, j).check();
        }
    }
}
