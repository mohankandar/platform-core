package com.documentplatform.syslog.spring;

import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;

/** Turns wrong syslog settings into Spring Boot's "APPLICATION FAILED TO START". */
final class SyslogFailureAnalyzer implements FailureAnalyzer {

    @Override
    public FailureAnalysis analyze(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof SyslogConfigException e) {
                return new FailureAnalysis(e.getMessage(), "Correct the platform.syslog settings listed above in the "
                        + "install config (docs/install/syslog.md), or give the app the beans named above, and start "
                        + "the app again.", e);
            }
        }
        return null;
    }
}
