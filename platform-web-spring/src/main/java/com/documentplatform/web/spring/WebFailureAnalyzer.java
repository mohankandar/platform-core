package com.documentplatform.web.spring;

import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;

/** Turns wrong web settings into Spring Boot's "APPLICATION FAILED TO START". */
final class WebFailureAnalyzer implements FailureAnalyzer {

    @Override
    public FailureAnalysis analyze(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof WebConfigException e) {
                return new FailureAnalysis(e.getMessage(), "Correct the platform.web settings listed above in the "
                        + "install config (docs/install/web.md), and start the app again.", e);
            }
        }
        return null;
    }
}
