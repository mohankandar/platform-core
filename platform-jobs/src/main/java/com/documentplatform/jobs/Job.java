package com.documentplatform.jobs;

import java.time.Duration;
import java.util.Set;

/**
 * A background job, run by a {@link JobRunner} every {@link #every()}.
 *
 * <p>A job stays <b>safe to run twice</b>: {@link Scope#ONE_INSTANCE} keeps it to one instance at a time while the
 * database answers, which removes the waste, not the need for that rule. It logs and stores ids, counts and codes only.
 */
public interface Job {

    /** The job's name, {@code [a-z0-9.-]{1,64}}, unique in the app (for example {@code modelgov.purge}). */
    String name();

    /** How often the job runs: 1 second to 7 days. A one-instance job runs once per interval per installation. */
    Duration every();

    /** Where the job runs; {@link Scope#ONE_INSTANCE} by default. */
    default Scope scope() {
        return Scope.ONE_INSTANCE;
    }

    /**
     * The work-gate conditions that pause this job: {@link WorkGate#ALL} (the default) for every condition, or the
     * names of some, or an empty set for a job that must run whatever the gate says (a purge, a check). A name the gate
     * does not have is ignored, so a job may name a condition of a module the app does not use.
     */
    default Set<String> gatedBy() {
        return WorkGate.ALL;
    }

    /**
     * One run. A job that writes in batches checks {@link JobContext#stillHeld()} between them and stops when it is
     * false; one that takes work per entity asks {@code context.gate().check(entity)} for each.
     *
     * @throws Exception a failure: recorded as {@link JobCode#JOB_FAILED} with the exception's own code, if it has one;
     *                   its text is never logged
     */
    void run(JobContext context) throws Exception;

    /** Where a job runs. */
    enum Scope {
        /** On one app instance at a time, through the lease row; the last run is shared by every instance. */
        ONE_INSTANCE,
        /** On every instance, with no lease (the erase guard's recheck, a sender woken by its own instance). */
        EVERY_INSTANCE
    }
}
