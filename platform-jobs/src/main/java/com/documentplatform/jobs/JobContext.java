package com.documentplatform.jobs;

import java.util.function.BooleanSupplier;

/** What a job's run may ask while it runs. Made by the {@link JobRunner}. */
public final class JobContext {

    private final String name;
    private final long fence;
    private final WorkGate gate;
    private final BooleanSupplier held;

    JobContext(String name, long fence, WorkGate gate, BooleanSupplier held) {
        this.name = name;
        this.fence = fence;
        this.gate = gate;
        this.held = held;
    }

    /** The job's name. */
    public String name() {
        return name;
    }

    /**
     * The lease's fence: grows by one at every claim, so a store may refuse a write from an older holder. Zero for an
     * every-instance job.
     */
    public long fence() {
        return fence;
    }

    /** The work gate as this job sees it: only the conditions the job is gated by. */
    public WorkGate gate() {
        return gate;
    }

    /**
     * Whether this run may go on: false once the lease is lost (not renewed in time, or taken over) or the runner is
     * stopping. A job that writes in batches checks it between them.
     */
    public boolean stillHeld() {
        return held.getAsBoolean() && !Thread.currentThread().isInterrupted();
    }
}
