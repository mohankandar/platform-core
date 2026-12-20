package com.documentplatform.syslog;

import com.documentplatform.errors.SafeText;

import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

/**
 * One declared param of an event type: a name and the kind of value it takes. There is no free-text kind, so a
 * document's text, a field value or a person's name has no place to go.
 *
 * @param name     the structured-data param name, {@code [a-z][A-Za-z0-9]{0,31}}
 * @param kind     what values it takes
 * @param choices  the allowed values of a {@link Kind#CHOICE}; empty for the other kinds
 * @param required whether every event of the type must have it
 */
public record Param(String name, Kind kind, List<String> choices, boolean required) {

    /** What a param's value may be. */
    public enum Kind {
        /**
         * An opaque ID: a UUID, a slot ID, a reference, a record ID. {@code [A-Za-z0-9._:-]{1,64}}, and nothing that
         * looks like a token or key ({@code SafeText}).
         */
        ID,
        /** A code name, for example {@code INT_CANT_CONNECT}. {@code [A-Z][A-Z0-9_]{1,63}}. */
        CODE,
        /** A whole number from 0. */
        COUNT,
        /** One of the declared values. */
        CHOICE,
        /** An instant, written RFC 3339 in UTC with milliseconds. */
        TIME
    }

    static final Pattern NAME = Pattern.compile("[a-z][A-Za-z0-9]{0,31}");
    static final Pattern ID_VALUE = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    static final Pattern CODE_VALUE = Pattern.compile("[A-Z][A-Z0-9_]{1,63}");

    public Param {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new SyslogException(SyslogCode.SYS_CATALOGUE_INVALID, "param name");
        }
        if (kind == null) throw new SyslogException(SyslogCode.SYS_CATALOGUE_INVALID, name);
        choices = choices == null ? List.of() : List.copyOf(choices);
        if (kind == Kind.CHOICE && choices.isEmpty()) {
            throw new SyslogException(SyslogCode.SYS_CATALOGUE_INVALID, name);
        }
        for (String c : choices) {
            if (!ID_VALUE.matcher(c).matches()) throw new SyslogException(SyslogCode.SYS_CATALOGUE_INVALID, name);
        }
    }

    public static Param id(String name) {
        return new Param(name, Kind.ID, List.of(), true);
    }

    public static Param code(String name) {
        return new Param(name, Kind.CODE, List.of(), true);
    }

    public static Param count(String name) {
        return new Param(name, Kind.COUNT, List.of(), true);
    }

    public static Param choice(String name, String... choices) {
        return new Param(name, Kind.CHOICE, List.of(choices), true);
    }

    public static Param time(String name) {
        return new Param(name, Kind.TIME, List.of(), true);
    }

    /** The same param, which an event may leave out. */
    public Param optional() {
        return new Param(name, kind, choices, false);
    }

    /** The value as written in the message, or null when it is not of this param's kind. */
    String written(Object value) {
        return switch (kind) {
            case ID -> value instanceof String s && ID_VALUE.matcher(s).matches() && SafeText.scrub(s).equals(s)
                    ? s : null;
            case CODE -> value instanceof String s && CODE_VALUE.matcher(s).matches() ? s : null;
            case CHOICE -> value instanceof String s && choices.contains(s) ? s : null;
            case COUNT -> switch (value) {
                case Long l when l >= 0 -> Long.toString(l);
                case Integer i when i >= 0 -> Integer.toString(i);
                case null, default -> null;
            };
            case TIME -> value instanceof Instant t ? Rfc5424.time(t) : null;
        };
    }
}
