package com.documentplatform.syslog;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * One event of a declared type with its values. Immutable: {@link #with} gives a new event. A value that is not of
 * its param's kind is kept out of the event and makes it invalid ({@link #problem()}); the value itself is never
 * kept, shown or logged.
 */
public final class SyslogEvent {

    /** Why an event cannot be sent: the name of the param that is wrong, undeclared or missing. */
    public record Problem(String param) {
        public static Problem of(String param) {
            return new Problem(param);
        }
    }

    private final SyslogEventType type;
    private final Map<String, String> values;
    private final Problem problem;

    private SyslogEvent(SyslogEventType type, Map<String, String> values, Problem problem) {
        this.type = type;
        this.values = values;
        this.problem = problem;
    }

    static SyslogEvent of(SyslogEventType type) {
        return new SyslogEvent(type, Map.of(), null);
    }

    public SyslogEventType type() {
        return type;
    }

    /**
     * The event with one more value. A value of the wrong kind or for an undeclared param marks the event invalid
     * (the first such param is named); it is not kept.
     */
    public SyslogEvent with(String param, Object value) {
        Param p = type.param(param);
        String written = p == null ? null : p.written(value);
        if (written == null) {
            return new SyslogEvent(type, values, problem != null ? problem : Problem.of(String.valueOf(param)));
        }
        Map<String, String> next = new LinkedHashMap<>(values);
        next.put(param, written);
        return new SyslogEvent(type, Map.copyOf(next), problem);
    }

    /** The first problem: a wrong or undeclared value, else a required param without a value; empty when valid. */
    public Optional<Problem> problem() {
        if (problem != null) return Optional.of(problem);
        for (Param p : type.params()) {
            if (p.required() && !values.containsKey(p.name())) return Optional.of(Problem.of(p.name()));
        }
        return Optional.empty();
    }

    /** The written value of a param, or null. */
    String written(String param) {
        return values.get(param);
    }

    @Override
    public String toString() {
        return "SyslogEvent[" + type.name() + (problem().isPresent() ? " invalid " + problem().get().param() : "")
                + "]";
    }
}
