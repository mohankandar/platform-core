package com.documentplatform.jobs.testkit;

import com.documentplatform.errors.PlatformCode;
import com.documentplatform.jobs.WorkGate;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A gate condition the test opens and closes, as a whole-app {@link WorkGate.Condition} and, per entity, as a
 * {@link WorkGate.EntityCondition}. Counts its calls, to show the gate's cache.
 */
public final class ManualGate implements WorkGate.Condition, WorkGate.EntityCondition {

    private final String name;
    private final AtomicInteger calls = new AtomicInteger();
    private final Set<UUID> closedEntities = new HashSet<>();
    private volatile WorkGate.Decision decision = WorkGate.Decision.OPEN;
    private volatile RuntimeException failure;

    public ManualGate(String name) {
        this.name = name;
    }

    @Override
    public String name() {
        return name;
    }

    public void close(PlatformCode code, String reason) {
        decision = WorkGate.Decision.closed(code, reason);
    }

    public void open() {
        decision = WorkGate.Decision.OPEN;
    }

    public synchronized void closeFor(UUID entity) {
        closedEntities.add(entity);
    }

    /** Every check throws {@code failure} (null to stop). */
    public void failWith(RuntimeException failure) {
        this.failure = failure;
    }

    public int calls() {
        return calls.get();
    }

    @Override
    public WorkGate.Decision check() {
        calls.incrementAndGet();
        if (failure != null) throw failure;
        return decision;
    }

    @Override
    public synchronized WorkGate.Decision check(UUID entity) {
        calls.incrementAndGet();
        if (failure != null) throw failure;
        return closedEntities.contains(entity) ? WorkGate.Decision.closed(null, "ENTITY_CLOSED") : WorkGate.Decision.OPEN;
    }
}
