package com.documentplatform.outbound;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.Optional;

/**
 * Reads a Retry-After header: seconds, or an HTTP date. {@link #parse} passes it through as it is; {@link #waitFor} gives
 * the wait to keep, capped.
 */
public final class RetryAfter {

    private RetryAfter() {
    }

    /**
     * The wait a Retry-After header asks for, from {@code now}, at most {@code longest}. Empty when it asks for none:
     * missing, unreadable, zero or a date already past.
     *
     * @throws IllegalArgumentException when {@code longest} is not above zero
     */
    public static Optional<Duration> waitFor(String header, Instant now, Duration longest) {
        Objects.requireNonNull(longest, "longest");
        if (longest.isNegative() || longest.isZero()) {
            throw new IllegalArgumentException("the longest wait must be above zero");
        }
        Duration asked = parse(header, now);
        if (asked == null || asked.isNegative() || asked.isZero()) return Optional.empty();
        return Optional.of(asked.compareTo(longest) > 0 ? longest : asked);
    }

    /** As the header says: seconds or the time to a date (zero for a date past); null when absent or unreadable. */
    public static Duration parse(String header, Instant now) {
        if (header == null || header.isBlank()) return null;
        String v = header.trim();
        if (v.matches("\\d{1,9}")) {
            return Duration.ofSeconds(Long.parseLong(v));
        }
        try {
            Duration d = Duration.between(now, ZonedDateTime.parse(v, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
            return d.isNegative() ? Duration.ZERO : d;
        } catch (DateTimeParseException unreadable) {
            return null;
        }
    }
}
