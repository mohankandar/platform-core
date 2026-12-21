package com.documentplatform.jobs.jdbc;

import com.documentplatform.errors.HasPlatformCode;
import com.documentplatform.errors.PlatformCode;
import com.documentplatform.jobs.JobCode;

/**
 * The job tables are not ready for this release, or could not be checked. The message names tables, rights, versions
 * and SQL states only, and says what to run.
 */
public final class JobSchemaException extends RuntimeException implements HasPlatformCode {

    private final JobCode code;

    JobSchemaException(JobCode code, String message) {
        super(message, null, false, false);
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
