package com.documentplatform.jobs;

import com.documentplatform.errors.HasPlatformCode;
import com.documentplatform.errors.PlatformCode;

/** A refusal or failure of the job helpers, with its code. The message names settings, jobs and codes, never data. */
public final class JobException extends RuntimeException implements HasPlatformCode {

    private final JobCode code;

    public JobException(JobCode code, String message) {
        super(code.name() + ": " + message, null, false, false);
        this.code = code;
    }

    public JobCode code() {
        return code;
    }

    @Override
    public PlatformCode platformCode() {
        return code;
    }
}
