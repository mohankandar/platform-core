package com.documentplatform.syslog.spring;

import com.documentplatform.syslog.DestinationStatus;
import com.documentplatform.syslog.Syslog;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;

import java.util.function.ToDoubleFunction;

/**
 * The meters of syslog out, per destination (tags are names only):
 * <ul>
 *   <li>{@code platform.syslog.events} (counter; tags {@code destination}, {@code result} = sent / dropped /
 *       refused);</li>
 *   <li>{@code platform.syslog.buffered} (gauge; events waiting);</li>
 *   <li>{@code platform.syslog.connected} (gauge; 1 connected, 0 not).</li>
 * </ul>
 */
public final class SyslogMeters implements MeterBinder {

    public static final String EVENTS = "platform.syslog.events";
    public static final String BUFFERED = "platform.syslog.buffered";
    public static final String CONNECTED = "platform.syslog.connected";

    private final Syslog syslog;

    SyslogMeters(Syslog syslog) {
        this.syslog = syslog;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        for (DestinationStatus d : syslog.destinations()) {
            String name = d.name();
            counter(registry, name, "sent", DestinationStatus::sent);
            counter(registry, name, "dropped", DestinationStatus::dropped);
            counter(registry, name, "refused", DestinationStatus::refused);
            Gauge.builder(BUFFERED, syslog, s -> status(s, name).buffered()).tag("destination", name)
                    .description("Events waiting to be sent").register(registry);
            Gauge.builder(CONNECTED, syslog, s -> status(s, name).connected() ? 1 : 0).tag("destination", name)
                    .description("1 connected, 0 not").register(registry);
        }
    }

    private void counter(MeterRegistry registry, String name, String result, ToDoubleFunction<DestinationStatus> f) {
        FunctionCounter.builder(EVENTS, syslog, s -> f.applyAsDouble(status(s, name))).tag("destination", name)
                .tag("result", result).description("Syslog events by result").register(registry);
    }

    private static DestinationStatus status(Syslog s, String name) {
        return s.destinations().stream().filter(d -> d.name().equals(name)).findFirst().orElseThrow();
    }
}
