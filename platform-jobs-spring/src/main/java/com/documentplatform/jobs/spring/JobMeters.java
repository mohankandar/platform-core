package com.documentplatform.jobs.spring;

import com.documentplatform.jobs.JobRunner;
import com.documentplatform.jobs.Outcome;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;

/**
 * {@code platform.job.runs{job,outcome}} (a counter per run: OK, FAILED, LEASE_LOST, SKIPPED_GATE) and
 * {@code platform.job.duration{job}} (a timer per run that ran). {@code job} is a fixed name, never a value.
 */
public final class JobMeters implements MeterBinder {

    private final JobRunner runner;

    public JobMeters(JobRunner runner) {
        this.runner = runner;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        runner.onRun((job, outcome, took) -> {
            registry.counter("platform.job.runs", "job", job, "outcome", outcome.name()).increment();
            if (outcome != Outcome.SKIPPED_GATE) registry.timer("platform.job.duration", "job", job).record(took);
        });
    }
}
