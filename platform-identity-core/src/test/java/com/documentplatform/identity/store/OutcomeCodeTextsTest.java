package com.documentplatform.identity.store;

import com.documentplatform.errors.PlatformCode;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

/** D-054: a success code says what happened, never the family's refusal text. */
class OutcomeCodeTextsTest {

    @Test
    void everyActivationSuccessHasItsOwnTexts() {
        checkSuccesses(ActivationOutcome.Result.values(), ActivationOutcome.Result::refused);
    }

    @Test
    void everyTimeZoneSuccessHasItsOwnTexts() {
        checkSuccesses(TimeZoneOutcome.Result.values(), TimeZoneOutcome.Result::refused);
    }

    @Test
    void refusalsKeepTheirKindAndTheirMessage() {
        for (ActivationOutcome.Result r : ActivationOutcome.Result.values()) {
            if (r.refused()) {
                assertEquals(PlatformCode.Kind.REFUSED, r.kind(), r.name());
                assertFalse(r.userMessage().isBlank(), r.name());
            }
        }
        for (TimeZoneOutcome.Result r : TimeZoneOutcome.Result.values()) {
            if (r.refused()) {
                assertEquals(PlatformCode.Kind.REFUSED, r.kind(), r.name());
                assertFalse(r.userMessage().isBlank(), r.name());
            }
        }
    }

    private static <R extends Enum<R> & PlatformCode> void checkSuccesses(R[] all, Predicate<R> refused) {
        List<R> successes = Arrays.stream(all).filter(refused.negate()).toList();
        assertFalse(successes.isEmpty());
        R refusal = Arrays.stream(all).filter(refused).findFirst().orElseThrow();
        Set<String> messages = new HashSet<>();
        for (R r : successes) {
            String message = r.userMessage();
            assertEquals(PlatformCode.Kind.INFO, r.kind(), r.name() + " is a success, so INFO");
            assertFalse(message.isBlank(), r.name());
            assertFalse(message.toLowerCase(Locale.ROOT).contains("could not"),
                    r.name() + " is a success; its message must not say 'could not': " + message);
            assertFalse(r.cause().isBlank(), r.name() + " cause");
            assertFalse(r.fix().isBlank(), r.name() + " fix");
            assertFalse(r.supportNote().isBlank(), r.name() + " support");
            assertNotEquals(refusal.supportNote(), r.supportNote(),
                    r.name() + " is a success; it must not inherit the refusals' support note");
            assertTrue(messages.add(message), r.name() + " shares its message with another success code");
        }
    }
}
