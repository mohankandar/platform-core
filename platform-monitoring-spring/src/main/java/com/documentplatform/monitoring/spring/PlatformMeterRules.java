package com.documentplatform.monitoring.spring;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.config.MeterFilterReply;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * The rules every exported meter follows, the app's included:
 * <ul>
 *   <li>a tag whose name says it holds a person ({@link #ALWAYS_DENIED} and the setting {@code denied-tags}) is
 *       removed from every meter;</li>
 *   <li>a tag value of a {@code platform.*} meter must look like a name, else it is exported as {@code invalid};</li>
 *   <li>a tag of a {@code platform.*} meter takes at most {@code max-tag-values} distinct values; beyond that no new
 *       series is made, so a wrong tag can never flood the installation's monitoring.</li>
 * </ul>
 * Each is logged once per meter and tag, with the code, the meter and the tag name, never the value.
 */
final class PlatformMeterRules implements MeterFilter {

    static final Set<String> ALWAYS_DENIED = Set.of("user", "username", "user.name", "email", "principal",
            "name.full");
    static final Pattern NAME = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    static final String INVALID = "invalid";
    private static final String PLATFORM = "platform.";
    private static final System.Logger LOG = System.getLogger(PlatformMeterRules.class.getName());

    private final Set<String> denied;
    private final int maxValues;
    private final Map<String, Set<String>> seen = new ConcurrentHashMap<>();
    private final Set<String> told = ConcurrentHashMap.newKeySet();

    PlatformMeterRules(List<String> moreDenied, int maxValues) {
        Set<String> d = new TreeSet<>(ALWAYS_DENIED);
        for (String t : moreDenied) d.add(t.trim().toLowerCase(Locale.ROOT));
        this.denied = Set.copyOf(d);
        this.maxValues = maxValues;
    }

    @Override
    public Meter.Id map(Meter.Id id) {
        boolean platform = id.getName().startsWith(PLATFORM);
        List<Tag> kept = new ArrayList<>();
        boolean changed = false;
        for (Tag t : id.getTagsAsIterable()) {
            if (denied.contains(t.getKey().toLowerCase(Locale.ROOT))) {
                tell(MetricsCode.MON_METRIC_TAG_DENIED, id.getName(), t.getKey());
                changed = true;
            } else if (platform && !NAME.matcher(t.getValue()).matches()) {
                tell(MetricsCode.MON_METRIC_TAG_INVALID, id.getName(), t.getKey());
                kept.add(Tag.of(t.getKey(), INVALID));
                changed = true;
            } else {
                kept.add(t);
            }
        }
        return changed ? id.replaceTags(kept) : id;
    }

    @Override
    public MeterFilterReply accept(Meter.Id id) {
        if (!id.getName().startsWith(PLATFORM)) return MeterFilterReply.NEUTRAL;
        for (Tag t : id.getTagsAsIterable()) {
            Set<String> values = seen.computeIfAbsent(id.getName() + "\u0000" + t.getKey(),
                    k -> ConcurrentHashMap.newKeySet());
            if (values.contains(t.getValue())) continue;
            synchronized (values) {
                if (values.size() >= maxValues) {
                    tell(MetricsCode.MON_METRIC_TAGS_LIMITED, id.getName(), t.getKey());
                    return MeterFilterReply.DENY;
                }
                values.add(t.getValue());
            }
        }
        return MeterFilterReply.NEUTRAL;
    }

    private void tell(MetricsCode code, String meter, String tag) {
        if (told.add(code + " " + meter + " " + tag)) {
            LOG.log(System.Logger.Level.WARNING, "code=" + code.code() + " meter=" + meter + " tag=" + tag);
        }
    }
}
