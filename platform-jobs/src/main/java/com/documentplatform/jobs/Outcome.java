package com.documentplatform.jobs;

/** How a job's last run ended. */
public enum Outcome {
    /** It finished. */
    OK,
    /** It threw ({@link JobCode#JOB_FAILED}). */
    FAILED,
    /** Its lease was lost while it ran ({@link JobCode#JOB_LEASE_LOST}). */
    LEASE_LOST,
    /** The work gate was closed, so it did not run; it runs as soon as the gate opens. */
    SKIPPED_GATE,
    /**
     * It ran, but its outcome could not be recorded: the lease store failed ({@link JobCode#JOB_STORE_FAILED}). Only
     * told to the run listeners, never stored; the job runs again once its lease runs out.
     */
    STORE_FAILED
}
