package com.documentplatform.jobs;

import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * The lease rows of the one-instance jobs (built: {@code jdbc.PostgresJobLeases}). Every time is the store's own (the
 * database's {@code now()}), never the caller's clock, so clock drift between instances cannot give two holders. A store
 * that cannot be reached throws {@link JobException} with {@link JobCode#JOB_STORE_FAILED}.
 */
public interface JobLeases {

    /**
     * Claims the job for {@code holder} when it is due and free (no holder, or the lease ended): the fence grows by one,
     * the lease runs for {@code lease}, the start is recorded. The row is made, due at once, on first use.
     *
     * @return the new fence, or empty when the job is not due or another holder has it
     */
    OptionalLong claim(String job, String holder, Duration lease);

    /** Extends the lease by {@code lease} from now; false when {@code holder} and {@code fence} no longer hold it. */
    boolean renew(String job, String holder, long fence, Duration lease);

    /**
     * Ends the run: frees the lease, records the end, the outcome and the code. The job is next due {@code next} after
     * the run's start, or stays due when {@code next} is null (a skip by the gate).
     *
     * @return false when {@code holder} and {@code fence} no longer hold it (nothing is written)
     */
    boolean finish(String job, String holder, long fence, Outcome outcome, String code, Duration next);

    /** Frees the lease without recording a run, the job staying due (a run cut off by stopping). */
    void release(String job, String holder, long fence);

    /** The job's row, or empty before its first claim. */
    Optional<JobState> read(String job);
}
