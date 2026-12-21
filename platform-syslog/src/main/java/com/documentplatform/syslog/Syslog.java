package com.documentplatform.syslog;

import com.documentplatform.errors.ReferenceId;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/**
 * Security events out to the installation's collectors. {@link #send} checks the event against the catalogue, puts
 * it in every destination's buffer and returns at once: it never blocks the app's thread and never throws because a
 * collector is slow or down.
 */
public final class Syslog implements AutoCloseable {

    /** Written first when the sender takes messages again after events were lost. */
    public static final SyslogEventType DROPPED = SyslogEventType.of("SYS_EVENTS_DROPPED", Severity.WARNING,
            "Syslog events were dropped", Param.count("count"), Param.count("firstSequence"),
            Param.count("lastSequence"));

    private final Map<String, SyslogEventType> catalogue;
    private final Rfc5424.Header header;
    private final Clock clock;
    private final List<DestinationSender> senders;
    private final ScheduledExecutorService timer;
    private volatile boolean stopped;

    private Syslog(Map<String, SyslogEventType> catalogue, Rfc5424.Header header, Clock clock,
                   List<DestinationSender> senders, ScheduledExecutorService timer) {
        this.catalogue = catalogue;
        this.header = header;
        this.clock = clock;
        this.senders = senders;
        this.timer = timer;
    }

    /**
     * Checks the settings and the catalogue, then starts one sender per destination (each connects at once).
     *
     * @throws SyslogException {@code SYS_PLAIN_NOT_ALLOWED} for TCP or UDP without {@code allowPlain} or on the
     *                         hosted service; {@code SYS_CATALOGUE_INVALID} for two types with one name
     */
    public static Syslog start(SyslogSettings settings, Collection<SyslogEventType> catalogue) {
        return start(settings, catalogue, Clock.systemUTC());
    }

    static Syslog start(SyslogSettings settings, Collection<SyslogEventType> catalogue, Clock clock) {
        Map<String, SyslogEventType> types = new HashMap<>();
        for (SyslogEventType t : catalogue) {
            if (t.name().equals(DROPPED.name()) || types.putIfAbsent(t.name(), t) != null) {
                throw new SyslogException(SyslogCode.SYS_CATALOGUE_INVALID, t.name());
            }
        }
        for (Destination d : settings.destinations()) {
            if (d.transport().plain() && (!d.allowPlain() || settings.installation().hosted())) {
                throw new SyslogException(SyslogCode.SYS_PLAIN_NOT_ALLOWED, d.name());
            }
        }
        Rfc5424.Header header = new Rfc5424.Header(settings.facility(), settings.hostname(), settings.appName(),
                Long.toString(ProcessHandle.current().pid()), settings.sdId());
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "syslog-write-timeouts");
            t.setDaemon(true);
            return t;
        });
        List<DestinationSender> senders = new ArrayList<>();
        for (Destination d : settings.destinations()) {
            senders.add(new DestinationSender(d, settings.installation(), header, clock, timer));
        }
        Syslog s = new Syslog(Map.copyOf(types), header, clock, List.copyOf(senders), timer);
        senders.forEach(DestinationSender::start);
        return s;
    }

    /**
     * Sends one event to every destination, with the request's reference when there is one.
     *
     * @return empty when the event was taken (sent, or dropped and counted when a buffer is full); else why it was
     * refused: {@code SYS_EVENT_INVALID} (a type outside the catalogue, a wrong, undeclared or missing value, or a
     * drop notice, which only the sender writes),
     * {@code SYS_EVENT_TOO_LONG}, or {@code SYS_STOPPED}
     */
    public Optional<SyslogCode> send(SyslogEvent event) {
        if (stopped) return Optional.of(SyslogCode.SYS_STOPPED);
        if (event == null || catalogue.get(event.type().name()) != event.type() || event.problem().isPresent()) {
            return refuse(SyslogCode.SYS_EVENT_INVALID);
        }
        String reference = ReferenceId.current();
        try {
            // once for every destination, with the longest sequence number any of them can write
            Rfc5424.format(header, event, reference, Rfc5424.MAX_SEQUENCE, clock.instant());
        } catch (SyslogException e) {
            return refuse(SyslogCode.SYS_EVENT_TOO_LONG);
        }
        for (DestinationSender s : senders) s.offer(event, reference);
        return Optional.empty();
    }

    private Optional<SyslogCode> refuse(SyslogCode code) {
        senders.forEach(DestinationSender::refuse);
        return Optional.of(code);
    }

    /** Each destination's state, in the settings' order. */
    public List<DestinationStatus> destinations() {
        return senders.stream().map(DestinationSender::status).toList();
    }

    /** The destinations as set, in the settings' order. */
    public List<Destination> settings() {
        return senders.stream().map(DestinationSender::destination).toList();
    }

    /** Stops taking events, drains each buffer for up to its drain time, then closes every connection. */
    @Override
    public void close() {
        if (stopped) return;
        stopped = true;
        senders.parallelStream().forEach(DestinationSender::stop);
        timer.shutdownNow();
    }
}
