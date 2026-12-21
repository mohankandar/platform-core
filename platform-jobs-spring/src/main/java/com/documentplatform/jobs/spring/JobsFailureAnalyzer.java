package com.documentplatform.jobs.spring;

import com.documentplatform.jobs.JobException;
import com.documentplatform.jobs.jdbc.JobSchemaException;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;

/** Turns wrong job settings and unready job tables into Spring Boot's "APPLICATION FAILED TO START". */
final class JobsFailureAnalyzer implements FailureAnalyzer {

    @Override
    public FailureAnalysis analyze(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof JobsConfigException || t instanceof JobException) {
                Throwable e = t;
                return new FailureAnalysis(e.getMessage(), "Correct what is listed above (the platform.jobs settings "
                        + "or the app's job beans, docs/install/jobs.md) and start the app again.", e);
            }
            if (t instanceof JobSchemaException e) {
                return new FailureAnalysis(e.code().name() + ": " + e.getMessage(), "Prepare the job tables as the "
                        + "message says (docs/install/jobs.md), then start the app again.", e);
            }
        }
        return null;
    }
}
