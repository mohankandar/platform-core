package com.documentplatform.jobs.spring;

import com.documentplatform.errors.HasPlatformCode;
import com.documentplatform.errors.PlatformCode;
import com.documentplatform.jobs.JobCode;

import java.util.List;

/** The job settings are wrong: every problem, by the setting's name, never a value ({@code JOB_SETTINGS_INVALID}). */
public final class JobsConfigException extends RuntimeException implements HasPlatformCode {

    private final List<String> problems;

    JobsConfigException(List<String> problems) {
        super(JobCode.JOB_SETTINGS_INVALID.name() + ": " + String.join("; ", problems), null, false, false);
        this.problems = List.copyOf(problems);
    }

    /** The problems, one per setting. */
    public List<String> problems() {
        return problems;
    }

    @Override
    public PlatformCode platformCode() {
        return JobCode.JOB_SETTINGS_INVALID;
    }
}
