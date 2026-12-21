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
    SKIPPED_GATE
}
