package com.documentplatform.syslog.monitoring;

import com.documentplatform.monitoring.DependencyCheck;
import com.documentplatform.monitoring.Verdict;
import com.documentplatform.syslog.Destination;
import com.documentplatform.syslog.DestinationStatus;
import com.documentplatform.syslog.Syslog;
import com.documentplatform.syslog.SyslogCode;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * One {@link DependencyCheck} per destination, {@code syslog:<name>}: WORKING while writing; HAVING_PROBLEMS while
 * reconnecting, with the buffer over 80 % or after events were dropped in the last hour; DOWN when the address or
 * the TLS handshake was refused, since that does not fix itself. Required only when the destination says so.
 */
public final class SyslogChecks {

    static final Duration DROPPED_WINDOW = Duration.ofHours(1);

    private SyslogChecks() {
    }

    public static List<DependencyCheck> of(Syslog syslog) {
        return of(syslog, Clock.systemUTC());
    }

    static List<DependencyCheck> of(Syslog syslog, Clock clock) {
        return syslog.settings().stream().<DependencyCheck>map(d -> new Check(syslog, d, clock)).toList();
    }

    private record Check(Syslog syslog, Destination destination, Clock clock) implements DependencyCheck {

        @Override
        public String name() {
            return "syslog:" + destination.name();
        }

        @Override
        public boolean requiredAtStartup() {
            return destination.required();
        }

        @Override
        public Verdict check() {
            DestinationStatus s = syslog.destinations().stream()
                    .filter(x -> x.name().equals(destination.name())).findFirst().orElseThrow();
            Map<String, Object> details = Map.of("destination", s.name(), "buffered", s.buffered(),
                    "dropped", s.dropped());
            if (!s.connected() && s.lastCode() != null) {
                return switch (s.lastCode()) {
                    case SYS_ADDRESS_REFUSED, SYS_TLS_REFUSED -> Verdict.down(s.lastCode(), details);
                    default -> Verdict.problems(s.lastCode(), details);
                };
            }
            if (s.buffered() * 5L > s.capacity() * 4L) return Verdict.problems(SyslogCode.SYS_BUFFER_FILLING, details);
            if (s.lastDroppedAt() != null && s.lastDroppedAt().isAfter(clock.instant().minus(DROPPED_WINDOW))) {
                return Verdict.problems(SyslogCode.SYS_EVENTS_DROPPED, details);
            }
            return Verdict.working();
        }
    }
}
