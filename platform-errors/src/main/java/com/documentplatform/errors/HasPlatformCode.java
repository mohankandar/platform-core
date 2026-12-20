package com.documentplatform.errors;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Optional;
import java.util.Set;

/**
 * An exception that carries its {@link PlatformCode}, so a caller (a monitoring check, an app's error handler) can
 * report the exact code, cause and fix instead of the exception's text.
 */
public interface HasPlatformCode {

    /** How deep {@link #codeOf} looks into a cause chain. */
    int MAX_CAUSE_DEPTH = 16;

    PlatformCode platformCode();

    /**
     * The code a failure carries: the first one in its cause chain, from the failure itself inwards, at most
     * {@value #MAX_CAUSE_DEPTH} levels deep. Never read from a message. A chain that loops ends; empty when no part
     * of the chain carries a code.
     */
    static Optional<PlatformCode> codeOf(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        int depth = 0;
        for (Throwable t = failure; t != null && depth < MAX_CAUSE_DEPTH && seen.add(t); t = t.getCause(), depth++) {
            if (t instanceof HasPlatformCode coded && coded.platformCode() != null) {
                return Optional.of(coded.platformCode());
            }
        }
        return Optional.empty();
    }
}
