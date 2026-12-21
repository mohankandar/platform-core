package com.documentplatform.jobs.testkit;

import com.documentplatform.jobs.Job;
import com.documentplatform.jobs.JobContext;
import com.documentplatform.jobs.WorkGate;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A job that records its runs. It may throw ({@link #failWith}), hold its run until told ({@link #holdEach}) or take a
 * set time ({@link #takes}); {@link #seen} keeps the contexts it ran with.
 */
public final class RecordingJob implements Job {

    private final String name;
    private final Duration every;
    private final Scope scope;
    private final Set<String> gatedBy;
    private final AtomicInteger runs = new AtomicInteger();
    private final List<JobContext> seen = new CopyOnWriteArrayList<>();
    private volatile Exception failure;
    private volatile Duration takes = Duration.ZERO;
    private volatile CountDownLatch hold;
    private volatile CountDownLatch started = new CountDownLatch(1);
    private final List<Boolean> heldAtEnd = new CopyOnWriteArrayList<>();

    public RecordingJob(String name, Duration every, Scope scope, Set<String> gatedBy) {
        this.name = name;
        this.every = every;
        this.scope = scope;
        this.gatedBy = gatedBy;
    }

    public static RecordingJob oneInstance(String name, Duration every) {
        return new RecordingJob(name, every, Scope.ONE_INSTANCE, WorkGate.ALL);
    }

    public static RecordingJob everyInstance(String name, Duration every) {
        return new RecordingJob(name, every, Scope.EVERY_INSTANCE, WorkGate.ALL);
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Duration every() {
        return every;
    }

    @Override
    public Scope scope() {
        return scope;
    }

    @Override
    public Set<String> gatedBy() {
        return gatedBy;
    }

    public RecordingJob failWith(Exception failure) {
        this.failure = failure;
        return this;
    }

    public RecordingJob takes(Duration takes) {
        this.takes = takes;
        return this;
    }

    /** Each run waits until {@link #release()} (or its thread is interrupted). */
    public RecordingJob holdEach() {
        this.hold = new CountDownLatch(1);
        return this;
    }

    public void release() {
        CountDownLatch h = hold;
        if (h != null) h.countDown();
    }

    /** Waits until a run has started. */
    public boolean awaitStart(Duration within) throws InterruptedException {
        return started.await(within.toMillis(), TimeUnit.MILLISECONDS);
    }

    public int runs() {
        return runs.get();
    }

    public List<JobContext> seen() {
        return seen;
    }

    /** Per finished run: whether {@link JobContext#stillHeld()} was true at its end. */
    public List<Boolean> heldAtEnd() {
        return heldAtEnd;
    }

    @Override
    public void run(JobContext context) throws Exception {
        runs.incrementAndGet();
        seen.add(context);
        started.countDown();
        CountDownLatch h = hold;
        if (h != null) h.await();
        if (!takes.isZero()) Thread.sleep(takes.toMillis());
        heldAtEnd.add(context.stillHeld());
        Exception f = failure;
        if (f != null) throw f;
    }
}
