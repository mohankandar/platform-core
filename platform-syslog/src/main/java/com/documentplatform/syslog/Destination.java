package com.documentplatform.syslog;

import com.documentplatform.outbound.ClientCertificate;

import java.time.Duration;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One collector messages go to. Each destination has its own buffer, connection and sequence numbers, so a slow one
 * never holds up another.
 *
 * @param name              {@code [a-z0-9-]{1,32}}, used in checks, meters and logs
 * @param host              the collector's host name or address (the TLS name check is on this name)
 * @param port              1 to 65535
 * @param transport         TLS, or TCP / UDP only with {@code allowPlain} on premises
 * @param framing           octet counting; line feed only over plain TCP
 * @param allowPlain        whether TCP or UDP may be used (never on the hosted service)
 * @param clientCertificate presented to collectors that require one (TLS only), or null
 * @param bufferEvents      how many events wait while the collector is slow or down, 100 to 1 000 000
 * @param connectTimeout    for one connect
 * @param writeTimeout      a write that takes longer closes the connection
 * @param drainOnStop       how long stopping waits for the buffer to empty
 * @param reconnectMin      the first wait after a failed connect, doubled up to {@code reconnectMax}
 * @param reconnectMax      the longest wait between connects
 * @param required          whether the app refuses to start (and is not ready) while the collector is down
 */
public record Destination(String name, String host, int port, Transport transport, Framing framing,
                          boolean allowPlain, ClientCertificate clientCertificate, int bufferEvents,
                          Duration connectTimeout, Duration writeTimeout, Duration drainOnStop,
                          Duration reconnectMin, Duration reconnectMax, boolean required) {

    static final Pattern NAME = Pattern.compile("[a-z0-9-]{1,32}");
    static final Pattern HOST = Pattern.compile("[A-Za-z0-9._:\\[\\]-]{1,253}");

    public Destination {
        if (name == null || !NAME.matcher(name).matches()) invalid("destination name");
        if (host == null || !HOST.matcher(host).matches()) invalid(name + ".host");
        if (port < 1 || port > 65535) invalid(name + ".port");
        Objects.requireNonNull(transport, "transport");
        Objects.requireNonNull(framing, "framing");
        if (framing == Framing.LF && transport != Transport.TCP) invalid(name + ".framing");
        if (clientCertificate != null && transport != Transport.TLS) invalid(name + ".client-certificate");
        if (bufferEvents < 100 || bufferEvents > 1_000_000) invalid(name + ".buffer.events");
        positive(connectTimeout, name + ".connect-timeout");
        positive(writeTimeout, name + ".write-timeout");
        if (drainOnStop == null || drainOnStop.isNegative()) invalid(name + ".drain-on-stop");
        positive(reconnectMin, name + ".reconnect-min");
        positive(reconnectMax, name + ".reconnect-max");
        if (reconnectMax.compareTo(reconnectMin) < 0) invalid(name + ".reconnect-max");
    }

    public static Destination tls(String name, String host, int port) {
        return of(name, host, port, Transport.TLS);
    }

    public static Destination tcp(String name, String host, int port) {
        return of(name, host, port, Transport.TCP);
    }

    public static Destination udp(String name, String host, int port) {
        return of(name, host, port, Transport.UDP);
    }

    /** With the defaults: octet counting, 10 000 events, connect 5 s, write 10 s, drain 5 s, reconnect 1 s to 60 s. */
    public static Destination of(String name, String host, int port, Transport transport) {
        return new Destination(name, host, port, transport, Framing.OCTET_COUNTING, false, null, 10_000,
                Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofSeconds(5), Duration.ofSeconds(1),
                Duration.ofSeconds(60), false);
    }

    public Destination withFraming(Framing f) {
        return new Destination(name, host, port, transport, f, allowPlain, clientCertificate, bufferEvents,
                connectTimeout, writeTimeout, drainOnStop, reconnectMin, reconnectMax, required);
    }

    public Destination withAllowPlain(boolean allow) {
        return new Destination(name, host, port, transport, framing, allow, clientCertificate, bufferEvents,
                connectTimeout, writeTimeout, drainOnStop, reconnectMin, reconnectMax, required);
    }

    public Destination withClientCertificate(ClientCertificate c) {
        return new Destination(name, host, port, transport, framing, allowPlain, c, bufferEvents,
                connectTimeout, writeTimeout, drainOnStop, reconnectMin, reconnectMax, required);
    }

    public Destination withBufferEvents(int events) {
        return new Destination(name, host, port, transport, framing, allowPlain, clientCertificate, events,
                connectTimeout, writeTimeout, drainOnStop, reconnectMin, reconnectMax, required);
    }

    public Destination withConnectTimeout(Duration d) {
        return new Destination(name, host, port, transport, framing, allowPlain, clientCertificate, bufferEvents,
                d, writeTimeout, drainOnStop, reconnectMin, reconnectMax, required);
    }

    public Destination withWriteTimeout(Duration d) {
        return new Destination(name, host, port, transport, framing, allowPlain, clientCertificate, bufferEvents,
                connectTimeout, d, drainOnStop, reconnectMin, reconnectMax, required);
    }

    public Destination withDrainOnStop(Duration d) {
        return new Destination(name, host, port, transport, framing, allowPlain, clientCertificate, bufferEvents,
                connectTimeout, writeTimeout, d, reconnectMin, reconnectMax, required);
    }

    public Destination withReconnect(Duration min, Duration max) {
        return new Destination(name, host, port, transport, framing, allowPlain, clientCertificate, bufferEvents,
                connectTimeout, writeTimeout, drainOnStop, min, max, required);
    }

    public Destination withRequired(boolean r) {
        return new Destination(name, host, port, transport, framing, allowPlain, clientCertificate, bufferEvents,
                connectTimeout, writeTimeout, drainOnStop, reconnectMin, reconnectMax, r);
    }

    private static void positive(Duration d, String what) {
        if (d == null || d.isZero() || d.isNegative()) invalid(what);
    }

    private static void invalid(String what) {
        throw new SyslogException(SyslogCode.SYSLOG_SETTINGS_INVALID, what);
    }

    @Override
    public String toString() {
        return "Destination[" + name + " " + transport + " " + host + ":" + port
                + (clientCertificate == null ? "" : " client certificate") + "]";
    }
}
