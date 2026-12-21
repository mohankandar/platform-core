package com.documentplatform.jobs;

import com.documentplatform.errors.PlatformCode;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * May new work start? Built from named {@link Condition}s (the whole app) and {@link EntityCondition}s (one entity),
 * each answering with its own module's code. A job asks before each run (the runner does) and between items; the app
 * may ask before its own intake. Viewing and export are never gated.
 *
 * <p>Each answer is kept for the gate's cache time, so a job asking per item does not call a key service per item. A
 * condition that throws counts as closed. A change of an app-wide condition from open to closed or back is logged once
 * ({@link JobCode#JOB_GATE_CLOSED} / {@link JobCode#JOB_GATE_OPEN}) with the condition's name and code.
 */
public interface WorkGate {

    /** In {@link Job#gatedBy()}: every condition of the gate. */
    Set<String> ALL = Set.of("*");

    /** A gate with no condition: always open. */
    WorkGate OPEN = of(List.of(), List.of(), Duration.ZERO, Clock.systemUTC());

    /** The app-wide conditions, in order; the first closed one decides. */
    Decision check();

    /** The app-wide conditions, then the entity's. */
    Decision check(UUID entity);

    /** The names of the gate's conditions. */
    Set<String> conditions();

    /** This gate restricted to {@code names} ({@link #ALL} for all of them; a name it does not have is ignored). */
    WorkGate only(Set<String> names);

    /**
     * A gate over {@code conditions} and {@code entityConditions}.
     *
     * @param cacheFor how long each answer is kept (0 to 10 minutes)
     * @throws JobException {@link JobCode#JOB_NAME_INVALID} when a name is not {@code [a-z0-9.-]{1,64}} or two share it
     */
    static WorkGate of(List<? extends Condition> conditions, List<? extends EntityCondition> entityConditions,
                       Duration cacheFor, Clock clock) {
        return new CachingGate(conditions, entityConditions, cacheFor, clock);
    }

    /** A condition for the whole app. */
    interface Condition {

        /** {@code [a-z0-9.-]{1,64}}, such as {@code erase-log}. */
        String name();

        /**
         * Open, or closed with the condition's code and a short reason (an enum name, never data; a reason that is not
         * {@code [A-Z0-9_]{1,64}} is left out of the log). It must answer within its own time limit (a call to another
         * service with a timeout): the gate waits for it, and so does every job and caller asking the gate meanwhile.
         */
        Decision check() throws Exception;
    }

    /** A condition per entity (for example: the entity has its wrapping key). */
    interface EntityCondition {

        String name();

        /** As {@link Condition#check()}, for one entity; it too must answer within its own time limit. */
        Decision check(UUID entity) throws Exception;
    }

    /**
     * An answer. When closed, {@code condition} names the condition (filled in by the gate), {@code code} is its code
     * (may be null when the condition's module has none) and {@code reason} a short fixed word such as a state's name.
     */
    record Decision(boolean open, String condition, PlatformCode code, String reason) {

        /** Open. */
        public static final Decision OPEN = new Decision(true, null, null, null);

        /** Closed, with the condition's code and reason; the gate fills in the condition's name. */
        public static Decision closed(PlatformCode code, String reason) {
            return new Decision(false, null, code, reason);
        }

        Decision named(String name) {
            return open ? this : new Decision(false, Objects.requireNonNull(name), code, reason);
        }
    }
}
