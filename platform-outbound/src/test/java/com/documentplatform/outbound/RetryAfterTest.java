package com.documentplatform.outbound;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RetryAfterTest {

    private static final Instant NOW = Instant.parse("2026-03-02T10:00:00Z");
    private static final Duration HOUR = Duration.ofHours(1);

    private static String date(Instant at) {
        return DateTimeFormatter.RFC_1123_DATE_TIME.format(at.atOffset(ZoneOffset.UTC));
    }

    @Test
    void aWaitInSecondsOrAsADateIsCappedAtTheLongest() {
        assertEquals(Optional.of(Duration.ofSeconds(120)), RetryAfter.waitFor("120", NOW, HOUR));
        assertEquals(Optional.of(Duration.ofSeconds(30)), RetryAfter.waitFor(" 30 ", NOW, HOUR));
        assertEquals(Optional.of(Duration.ofMinutes(5)), RetryAfter.waitFor(date(NOW.plusSeconds(300)), NOW, HOUR));
        assertEquals(Optional.of(HOUR), RetryAfter.waitFor("7200", NOW, HOUR));
        assertEquals(Optional.of(HOUR), RetryAfter.waitFor(date(NOW.plusSeconds(86_400)), NOW, HOUR));
    }

    @Test
    void missingUnreadableZeroOrPastGiveNoWait() {
        for (String header : new String[] {null, "", "  ", "soon", "-5", "+5", "1.5", "0", "0000",
                date(NOW), date(NOW.minusSeconds(60)), "9999999999"}) {
            assertEquals(Optional.empty(), RetryAfter.waitFor(header, NOW, HOUR), String.valueOf(header));
        }
    }

    @Test
    void theLongestMustBeAWait() {
        assertThrows(IllegalArgumentException.class, () -> RetryAfter.waitFor("5", NOW, Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> RetryAfter.waitFor("5", NOW, Duration.ofSeconds(-1)));
        assertThrows(NullPointerException.class, () -> RetryAfter.waitFor("5", NOW, null));
    }

    @Test
    void parseKeepsItsOwnMeaningForItsCallers() {
        assertEquals(Duration.ofSeconds(7200), RetryAfter.parse("7200", NOW), "no cap");
        assertEquals(Duration.ZERO, RetryAfter.parse(date(NOW.minusSeconds(60)), NOW), "a past date is zero");
        assertNull(RetryAfter.parse("soon", NOW));
    }
}
