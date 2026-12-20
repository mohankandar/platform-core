package com.documentplatform.syslog;

import com.documentplatform.outbound.Installation;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The buffer and the one sender thread of one destination. {@link #offer} never blocks: a full buffer drops the
 * newest event, and the lost range is the first thing written once the collector takes messages again.
 */
final class DestinationSender {

    /** While idle the sender waits for an offer; it looks again after this long to notice a closed connection. */
    private static final long IDLE_CHECK_MILLIS = 1000;
    private static final System.Logger LOG = System.getLogger(DestinationSender.class.getName());

    private final Destination d;
    private final Installation installation;
    private final Rfc5424.Header header;
    private final Clock clock;
    private final ScheduledExecutorService timer;
    private final ArrayBlockingQueue<String> buffer;
    private final Thread thread;
    private final Object waiting = new Object();

    private long sequence;
    private long dropFirst;
    private long dropLast;
    private long dropPending;

    private final AtomicLong sent = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong refused = new AtomicLong();
    private volatile SyslogCode lastCode;
    private volatile Instant lastDroppedAt;
    private volatile Link link;
    private volatile boolean stopping;
    private volatile long stopBy;

    DestinationSender(Destination d, Installation installation, Rfc5424.Header header, Clock clock,
                      ScheduledExecutorService timer) {
        this.d = d;
        this.installation = installation;
        this.header = header;
        this.clock = clock;
        this.timer = timer;
        this.buffer = new ArrayBlockingQueue<>(d.bufferEvents());
        this.thread = Thread.ofPlatform().daemon().name("syslog-" + d.name()).unstarted(this::run);
    }

    void start() {
        thread.start();
    }

    Destination destination() {
        return d;
    }

    /**
     * Numbers and formats the event and puts it in the buffer; drops it when the buffer is full.
     *
     * @throws SyslogException {@code SYS_EVENT_TOO_LONG}
     */
    synchronized void offer(SyslogEvent e, String reference) {
        String message = Rfc5424.format(header, e, reference, sequence + 1, clock.instant());
        sequence++;
        if (stopping || !buffer.offer(message)) drop(sequence);
        else synchronized (waiting) {
            waiting.notifyAll();
        }
    }

    void refuse() {
        refused.incrementAndGet();
    }

    private synchronized void drop(long seq) {
        if (dropPending == 0) dropFirst = seq;
        dropLast = seq;
        dropPending++;
        dropped.incrementAndGet();
        lastDroppedAt = clock.instant();
    }

    /** The notice of the dropped range, numbered after everything offered so far; null when nothing was dropped. */
    private synchronized String takeDropNotice() {
        if (dropPending == 0) return null;
        SyslogEvent notice = Syslog.DROPPED.event().with("count", dropPending)
                .with("firstSequence", Rfc5424.sequenceId(dropFirst))
                .with("lastSequence", Rfc5424.sequenceId(dropLast));
        dropPending = 0;
        sequence++;
        return Rfc5424.format(header, notice, null, sequence, clock.instant());
    }

    DestinationStatus status() {
        Link l = link;
        return new DestinationStatus(d.name(), l != null && l.open(), buffer.size(), d.bufferEvents(), sent.get(),
                dropped.get(), refused.get(), lastCode, lastDroppedAt);
    }

    /** Stops taking events, drains for up to the destination's drain time, then counts what is left as dropped. */
    void stop() {
        stopBy = System.nanoTime() + d.drainOnStop().toNanos();
        stopping = true;
        thread.interrupt();
        try {
            thread.join(d.drainOnStop().plusSeconds(2).toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        int left = 0;
        while (buffer.poll() != null) {
            left++;
            drop(0);
        }
        closeLink();
        if (left > 0) {
            LOG.log(System.Logger.Level.WARNING, "destination=" + d.name() + " code="
                    + SyslogCode.SYS_EVENTS_DROPPED.code() + " count=" + left);
        }
    }

    private void run() {
        Duration wait = d.reconnectMin();
        String notice = null;
        while (!(stopping && (buffer.isEmpty() && notice == null || System.nanoTime() > stopBy))) {
            if (link == null || !link.open()) {
                if (!connect()) {
                    pause(wait);
                    wait = next(wait);
                    continue;
                }
                wait = d.reconnectMin();
            }
            if (notice == null) notice = takeDropNotice();
            String message = notice != null ? notice : nextMessage();
            if (message == null) continue;
            try {
                link.write(message);
                sent.incrementAndGet();
                if (message == notice) notice = null;
                else buffer.poll();
            } catch (IOException e) {
                fail(SyslogCode.SYS_WRITE_FAILED);
                if (d.transport() == Transport.UDP && message != notice) {
                    buffer.poll();
                    drop(0);
                }
            }
        }
    }

    private String nextMessage() {
        String m = buffer.peek();
        if (m == null && !stopping) {
            synchronized (waiting) {
                try {
                    if (buffer.isEmpty() && !stopping) waiting.wait(IDLE_CHECK_MILLIS);
                } catch (InterruptedException e) {
                    // stopping: the loop checks
                }
            }
        }
        return m;
    }

    private boolean connect() {
        try {
            link = Link.open(d, installation, timer);
            if (lastCode != null) {
                LOG.log(System.Logger.Level.INFO, "destination=" + d.name() + " state=connected");
            }
            return true;
        } catch (Link.Refused r) {
            fail(r.code);
            return false;
        }
    }

    private void fail(SyslogCode code) {
        closeLink();
        if (code != lastCode) {
            LOG.log(System.Logger.Level.WARNING, "destination=" + d.name() + " state=disconnected code=" + code.code());
        }
        lastCode = code;
    }

    private void closeLink() {
        Link l = link;
        if (l != null) l.close();
        link = null;
    }

    private void pause(Duration wait) {
        long jitter = ThreadLocalRandom.current().nextLong(Math.max(1, wait.toMillis() / 5));
        long millis = wait.toMillis() + jitter;
        if (stopping) millis = Math.min(millis, Math.max(0, (stopBy - System.nanoTime()) / 1_000_000));
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            // stopping: the loop checks
        }
    }

    private Duration next(Duration wait) {
        Duration doubled = wait.multipliedBy(2);
        return doubled.compareTo(d.reconnectMax()) > 0 ? d.reconnectMax() : doubled;
    }
}
