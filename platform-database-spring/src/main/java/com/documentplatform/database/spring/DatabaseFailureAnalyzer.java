package com.documentplatform.database.spring;

import com.documentplatform.database.DatabaseRefusedException;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;

/** Turns a refused database address, pool or time limit into Spring Boot's "APPLICATION FAILED TO START". */
final class DatabaseFailureAnalyzer implements FailureAnalyzer {

    @Override
    public FailureAnalysis analyze(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof DatabaseRefusedException e) {
                return new FailureAnalysis(e.getMessage(), "Correct the database setting named above in the install "
                        + "config (docs/install/database.md) and start the app again.", e);
            }
        }
        return null;
    }
}
