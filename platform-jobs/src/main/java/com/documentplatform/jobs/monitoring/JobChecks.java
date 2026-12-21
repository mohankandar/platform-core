package com.documentplatform.jobs.monitoring;

import com.documentplatform.jobs.Job;
import com.documentplatform.jobs.JobCode;
import com.documentplatform.jobs.JobException;
import com.documentplatform.jobs.JobRunner;
import com.documentplatform.jobs.JobState;
import com.documentplatform.jobs.Outcome;
import com.documentplatform.monitoring.DependencyCheck;
import com.documentplatform.monitoring.MonitoringCode;
import com.documentplatform.monitoring.Verdict;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
        return runner.jobs().stream().map(j -> of(runner, j.name())).toList();
    }

    /** The check of one job. */
    public static DependencyCheck of(JobRunner runner, String job) {
        if (runner.jobs().stream().map(Job::name).noneMatch(job::equals)) {
            throw new IllegalArgumentException("No job of that name");
        }
        return new Check(runner, job);
    }

    private record Check(JobRunner runner, String job) implements DependencyCheck {

        @Override
        public String name() {
            return "job:" + job;
        }

        @Override
        public String group() {
            return "jobs";
        }

        @Override
        public Verdict check() {
            Optional<JobState> read;
            try {
                read = runner.state(job);
            } catch (JobException e) {
                return Verdict.down(JobCode.JOB_STORE_FAILED);
            }
            if (read.isEmpty()) return Verdict.working(MonitoringCode.MON_WORKING, Map.of("lastOutcome", "none yet"));
            JobState s = read.get();
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("lastOutcome", s.lastOutcome() == null ? "none yet" : s.lastOutcome().name());
            if (s.lastCode() != null) details.put("lastCode", s.lastCode());
            if (s.lastFinished() != null) details.put("lastFinished", s.lastFinished().toString());
            if (s.nextDue() != null) details.put("nextDue", s.nextDue().toString());
            if (s.holder() != null) details.put("runningOn", s.holder());
            if (s.lastOutcome() == Outcome.FAILED) return Verdict.problems(JobCode.JOB_FAILED, details);
            if (s.lastOutcome() == Outcome.LEASE_LOST) return Verdict.problems(JobCode.JOB_LEASE_LOST, details);
            if (s.lastOutcome() != Outcome.SKIPPED_GATE && s.nextDue() != null && s.now() != null) {
                Duration late = Duration.between(s.nextDue(), s.now());
                if (late.compareTo(runner.every(job).multipliedBy(3)) > 0) {
                    return Verdict.problems(JobCode.JOB_OVERDUE, details);
                }
            }
            return Verdict.working(MonitoringCode.MON_WORKING, details);
        }
    }
}
