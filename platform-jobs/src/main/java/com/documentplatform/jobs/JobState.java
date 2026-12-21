package com.documentplatform.jobs;

import java.time.Instant;

/**
 * What is known of a job: for a one-instance job its lease row (the same on every instance), for an every-instance job
 * this instance's own runs. Times are the database's for a one-instance job, the runner's clock otherwise.
 *
 * @param holder       the instance running it now, or null
 * @param fence        the last claim's fence (0 for an every-instance job)
 * @param leaseUntil   when the current lease ends, or null when free
 * @param nextDue      when the job is next due
 * @param lastStarted  the last run's start, or null
 * @param lastFinished the last run's end, or null
 * @param lastOutcome  how the last run ended, or null before the first
 * @param lastCode     the last run's code name (the job's own code, or the condition's), or null
 * @param now          the time this was read
 */
public record JobState(String job, String holder, long fence, Instant leaseUntil, Instant nextDue, Instant lastStarted,
                       Instant lastFinished, Outcome lastOutcome, String lastCode, Instant now) {
}
