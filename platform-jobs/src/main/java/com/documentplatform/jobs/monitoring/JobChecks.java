package com.documentplatform.jobs.monitoring;

import com.documentplatform.jobs.JobRunner;
import com.documentplatform.monitoring.DependencyCheck;

import java.util.List;

/**
 * One {@link DependencyCheck} per job, named {@code job:<name>}, group {@code jobs}; never required, never readiness.
 * WORKING after a run that finished or was skipped by a closed gate (the condition's own check already reports it);
 * HAVING_PROBLEMS when the last run failed ({@code JOB_FAILED}, the job's code in the details), its lease was lost
 * ({@code JOB_LEASE_LOST}) or no run finished within three intervals after it was due ({@code JOB_OVERDUE}); DOWN when
 * the lease row cannot be read ({@code JOB_STORE_FAILED}).
 */
public final class JobChecks {

    private JobChecks() {
    }

    /** One check per job of {@code runner}. */
    public static List<DependencyCheck> of(JobRunner runner) {
        throw new UnsupportedOperationException("not built yet");
    }

    /** The check of one job. */
    public static DependencyCheck of(JobRunner runner, String job) {
        throw new UnsupportedOperationException("not built yet");
    }
}
