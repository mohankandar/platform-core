package com.documentplatform.syslog.spring;

import com.documentplatform.errors.FailureLog;
import com.documentplatform.errors.PlatformError;
import com.documentplatform.syslog.Syslog;
import com.documentplatform.syslog.SyslogEvent;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Sends each new failure of the {@link FailureLog}: its code and reference only, never the cause text (which can
 * name an address). The log keeps the last {@value FailureLog#KEEP}; it is read every few seconds, so a burst larger
 * than that between two reads is sent as the newest {@value FailureLog#KEEP}.
 */
final class FailureFeed implements AutoCloseable {

    static final Duration EVERY = Duration.ofSeconds(5);

    private final Syslog syslog;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "syslog-failures");
        t.setDaemon(true);
        return t;
    });
    private PlatformError lastSent;

    FailureFeed(Syslog syslog) {
        this.syslog = syslog;
        List<PlatformError> now = FailureLog.recent(1);
        this.lastSent = now.isEmpty() ? null : now.get(0);
    }

    void start() {
        timer.scheduleWithFixedDelay(this::sendNew, EVERY.toMillis(), EVERY.toMillis(), TimeUnit.MILLISECONDS);
    }

    synchronized void sendNew() {
        List<PlatformError> newer = new ArrayList<>();
        for (PlatformError e : FailureLog.recent(FailureLog.KEEP)) {
            if (e == lastSent) break;
            newer.add(e);
        }
        if (newer.isEmpty()) return;
        lastSent = newer.get(0);
        for (PlatformError e : newer.reversed()) {
            SyslogEvent ev = PlatformEvents.PLATFORM_FAILURE.event().with("code", e.code().code());
            if (e.reference() != null) ev = ev.with("reference", e.reference());
            syslog.send(ev);
        }
    }

    @Override
    public void close() {
        timer.shutdownNow();
    }
}
