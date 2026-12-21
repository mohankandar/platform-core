package com.documentplatform.jobs;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The work gate: conditions in order, each answer kept for {@code cacheFor}. */
final class CachingGate implements WorkGate {

    CachingGate(List<? extends Condition> conditions, List<? extends EntityCondition> entityConditions,
                Duration cacheFor, Clock clock) {
    }

    @Override
    public Decision check() {
        throw new UnsupportedOperationException("not built yet");
    }

    @Override
    public Decision check(UUID entity) {
        throw new UnsupportedOperationException("not built yet");
    }

    @Override
    public Set<String> conditions() {
        throw new UnsupportedOperationException("not built yet");
    }

    @Override
    public WorkGate only(Set<String> names) {
        throw new UnsupportedOperationException("not built yet");
    }
}
