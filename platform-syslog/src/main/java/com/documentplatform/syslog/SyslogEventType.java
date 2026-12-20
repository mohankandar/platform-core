package com.documentplatform.syslog;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One kind of event the app sends, declared once: its message ID, severity, fixed text and params. Every event is an
 * instance of a declared type ({@link #event()}).
 *
 * @param name     the message ID, {@code [A-Z][A-Z0-9_]{0,31}} (RFC 5424 allows 32)
 * @param severity fixed for the type
 * @param text     the message text, printable ASCII, 1 to 200 characters; never a value
 * @param params   the params, in the order they are written
 */
public record SyslogEventType(String name, Severity severity, String text, List<Param> params) {

    static final Pattern NAME = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");
    static final Pattern TEXT = Pattern.compile("[\\x20-\\x7E]{1,200}");

    public SyslogEventType {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new SyslogException(SyslogCode.SYS_CATALOGUE_INVALID, "type name");
        }
        if (severity == null) throw new SyslogException(SyslogCode.SYS_CATALOGUE_INVALID, name);
        if (text == null || !TEXT.matcher(text).matches()) {
            throw new SyslogException(SyslogCode.SYS_CATALOGUE_INVALID, name + " text");
        }
        params = params == null ? List.of() : List.copyOf(params);
        Set<String> seen = new HashSet<>();
        for (Param p : params) {
            if (!seen.add(p.name()) || p.name().equals(Rfc5424.REF)) {
                throw new SyslogException(SyslogCode.SYS_CATALOGUE_INVALID, name + " " + p.name());
            }
        }
    }

    public static SyslogEventType of(String name, Severity severity, String text, Param... params) {
        return new SyslogEventType(name, severity, text, List.of(params));
    }

    /** A new event of this type with no values yet. */
    public SyslogEvent event() {
        return SyslogEvent.of(this);
    }

    Param param(String paramName) {
        for (Param p : params) if (p.name().equals(paramName)) return p;
        return null;
    }
}
