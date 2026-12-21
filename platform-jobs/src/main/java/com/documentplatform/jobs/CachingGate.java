package com.documentplatform.jobs;

import com.documentplatform.errors.HasPlatformCode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** The work gate: conditions in order, each answer kept for {@code cacheFor}. */
final class CachingGate implements WorkGate {

    static final Pattern NAME = Pattern.compile("[a-z0-9.-]{1,64}");
    private static final Pattern REASON = Pattern.compile("[A-Z0-9_]{1,64}");
    private static final System.Logger LOG = System.getLogger(CachingGate.class.getName());
    private static final Duration LONGEST_CACHE = Duration.ofMinutes(10);
    /** Kept answers per entity condition before the oldest are dropped all at once. */
    private static final int MOST_ENTITIES = 10_000;

    private final List<Kept> conditions;
    private final List<KeptPerEntity> entityConditions;
    private final Set<String> names;

    CachingGate(List<? extends Condition> conditions, List<? extends EntityCondition> entityConditions,
                Duration cacheFor, Clock clock) {
        Objects.requireNonNull(cacheFor, "cacheFor");
        Objects.requireNonNull(clock, "clock");
        if (cacheFor.isNegative() || cacheFor.compareTo(LONGEST_CACHE) > 0) {
            throw new JobException(JobCode.JOB_SETTINGS_INVALID, "the gate's cache time must be 0 to 10 minutes");
        }
        Map<String, Object> seen = new LinkedHashMap<>();
        List<Kept> app = new ArrayList<>();
        for (Condition c : conditions) {
            app.add(new Kept(checked(c.name(), c, seen), c, cacheFor, clock));
        }
        List<KeptPerEntity> perEntity = new ArrayList<>();
        for (EntityCondition c : entityConditions) {
            perEntity.add(new KeptPerEntity(checked(c.name(), c, seen), c, cacheFor, clock));
        }
        this.conditions = List.copyOf(app);
        this.entityConditions = List.copyOf(perEntity);
        this.names = Set.copyOf(seen.keySet());
    }

    private CachingGate(List<Kept> conditions, List<KeptPerEntity> entityConditions) {
        this.conditions = conditions;
        this.entityConditions = entityConditions;
        Set<String> n = new LinkedHashSet<>();
        conditions.forEach(c -> n.add(c.name));
        entityConditions.forEach(c -> n.add(c.name));
        this.names = Set.copyOf(n);
    }

    /** The name, if of its form and not used by another condition (one object may be both kinds under one name). */
    private static String checked(String name, Object condition, Map<String, Object> seen) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new JobException(JobCode.JOB_NAME_INVALID, "a work-gate condition is named \"" + safe(name)
                    + "\"; a name is 1 to 64 lower-case letters, digits, dots and dashes");
        }
        Object before = seen.putIfAbsent(name, condition);
        if (before != null && before != condition) {
            throw new JobException(JobCode.JOB_NAME_INVALID, "two work-gate conditions are named " + name);
        }
        return name;
    }

    /** A name as given, cut short and kept to printable ASCII, for a refusal message. */
    static String safe(String name) {
        if (name == null) return "";
        String s = name.length() > 64 ? name.substring(0, 64) : name;
        return s.replaceAll("[^\\x20-\\x7E]", "?");
    }

    @Override
    public Decision check() {
        for (Kept c : conditions) {
            Decision d = c.get();
            if (!d.open()) return d;
        }
        return Decision.OPEN;
    }

    @Override
    public Decision check(UUID entity) {
        Objects.requireNonNull(entity, "entity");
        Decision d = check();
        if (!d.open()) return d;
        for (KeptPerEntity c : entityConditions) {
            Decision e = c.get(entity);
            if (!e.open()) return e;
        }
        return Decision.OPEN;
    }

    @Override
    public Set<String> conditions() {
        return names;
    }

    @Override
    public WorkGate only(Set<String> wanted) {
        if (wanted.equals(ALL)) return this;
        return new CachingGate(conditions.stream().filter(c -> wanted.contains(c.name)).toList(),
                entityConditions.stream().filter(c -> wanted.contains(c.name)).toList());
    }

    private static Decision failed(String name, Exception e) {
        return new Decision(false, name, HasPlatformCode.codeOf(e).orElse(null), "CHECK_FAILED");
    }

    /** One app-wide condition with its kept answer; logs each change between open and closed once. */
    private static final class Kept {
        final String name;
        private final Condition condition;
        private final Duration cacheFor;
        private final Clock clock;
        private Decision last;
        private Instant until = Instant.MIN;
        private Boolean wasOpen;

        Kept(String name, Condition condition, Duration cacheFor, Clock clock) {
            this.name = name;
            this.condition = condition;
            this.cacheFor = cacheFor;
            this.clock = clock;
        }

        synchronized Decision get() {
            Instant now = clock.instant();
            if (last != null && now.isBefore(until)) return last;
            Decision d;
            try {
                Decision got = condition.check();
                d = got == null ? failed(name, new IllegalStateException()) : got.named(name);
            } catch (Exception e) {
                d = failed(name, e);
            }
            last = d;
            until = now.plus(cacheFor);
            if (wasOpen == null ? !d.open() : wasOpen != d.open()) {
                if (d.open()) {
                    LOG.log(System.Logger.Level.INFO, "{0}: work gate condition {1} is open again",
                            JobCode.JOB_GATE_OPEN, name);
                } else {
                    LOG.log(System.Logger.Level.WARNING, "{0}: work gate condition {1} is closed ({2}, {3})",
                            JobCode.JOB_GATE_CLOSED, name, d.code() == null ? "no code" : d.code().name(),
                            reason(d.reason()));
                }
            }
            wasOpen = d.open();
            return d;
        }
    }

    /** The condition's reason for the log: a fixed word only, so a careless condition's data stays out. */
    static String reason(String reason) {
        if (reason == null) return "no reason";
        return REASON.matcher(reason).matches() ? reason : "reason withheld";
    }

    /** One entity condition with its kept answers per entity. */
    private static final class KeptPerEntity {
        final String name;
        private final EntityCondition condition;
        private final Duration cacheFor;
        private final Clock clock;
        private final Map<UUID, Entry> kept = new ConcurrentHashMap<>();

        KeptPerEntity(String name, EntityCondition condition, Duration cacheFor, Clock clock) {
            this.name = name;
            this.condition = condition;
            this.cacheFor = cacheFor;
            this.clock = clock;
        }

        Decision get(UUID entity) {
            Instant now = clock.instant();
            Entry e = kept.get(entity);
            if (e != null && now.isBefore(e.until)) return e.decision;
            Decision d;
            try {
                Decision got = condition.check(entity);
                d = got == null ? failed(name, new IllegalStateException()) : got.named(name);
            } catch (Exception ex) {
                d = failed(name, ex);
            }
            if (kept.size() >= MOST_ENTITIES) kept.clear();
            if (!cacheFor.isZero()) kept.put(entity, new Entry(d, now.plus(cacheFor)));
            return d;
        }

        private record Entry(Decision decision, Instant until) {
        }
    }

}
