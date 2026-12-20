package com.documentplatform.syslog;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** Writes one RFC 5424 message. Every part is printable ASCII, so the message needs no UTF-8 byte order mark. */
final class Rfc5424 {

    /** The largest message every collector must take (RFC 5425 §4.3.1); a longer one is refused, never cut. */
    static final int MAX_OCTETS = 2048;
    static final String REF = "ref";
    private static final long MAX_SEQUENCE = 2147483647L;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'")
            .withZone(ZoneOffset.UTC);

    /** The parts every message of one sender shares. */
    record Header(Facility facility, String hostname, String appName, String procId, String sdId) {
    }

    private Rfc5424() {
    }

    /**
     * @param reference the request's reference, or null
     * @param sequence  the destination's running count from 1 (written wrapped, {@link #sequenceId})
     * @throws SyslogException {@code SYS_EVENT_TOO_LONG} above {@link #MAX_OCTETS}
     */
    static String format(Header h, SyslogEvent e, String reference, long sequence, Instant at) {
        SyslogEventType t = e.type();
        StringBuilder b = new StringBuilder(256);
        b.append('<').append(h.facility().value() * 8 + t.severity().value()).append(">1 ")
                .append(time(at)).append(' ').append(h.hostname()).append(' ').append(h.appName()).append(' ')
                .append(h.procId()).append(' ').append(t.name())
                .append(" [meta sequenceId=\"").append(sequenceId(sequence)).append("\"]");
        StringBuilder params = new StringBuilder();
        for (Param p : t.params()) {
            String v = e.written(p.name());
            if (v != null) params.append(' ').append(p.name()).append("=\"").append(escape(v)).append('"');
        }
        if (reference != null && Param.ID_VALUE.matcher(reference).matches()) {
            params.append(' ').append(REF).append("=\"").append(escape(reference)).append('"');
        }
        if (!params.isEmpty()) b.append('[').append(h.sdId()).append(params).append(']');
        b.append(' ').append(t.text());
        String m = b.toString();
        if (m.getBytes(StandardCharsets.US_ASCII).length > MAX_OCTETS) {
            throw new SyslogException(SyslogCode.SYS_EVENT_TOO_LONG, t.name());
        }
        return m;
    }

    static String time(Instant t) {
        return TIME.format(t);
    }

    /** 1 to 2147483647, then 1 again (RFC 5424 §7.3.1). */
    static long sequenceId(long n) {
        return (n - 1) % MAX_SEQUENCE + 1;
    }

    /** The three characters RFC 5424 §6.3.3 escapes in a param value. */
    static String escape(String v) {
        StringBuilder b = new StringBuilder(v.length());
        for (char c : v.toCharArray()) {
            if (c == '"' || c == '\\' || c == ']') b.append('\\');
            b.append(c);
        }
        return b.toString();
    }
}
