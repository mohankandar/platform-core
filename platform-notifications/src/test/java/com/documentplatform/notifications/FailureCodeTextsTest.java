package com.documentplatform.notifications;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A delivery code's message promises a retry only when the outbox really tries again. */
class FailureCodeTextsTest {

    @Test
    void theMessageSaysItIsTriedAgainExactlyWhenTheCodeIsRetried() {
        for (FailureCode code : FailureCode.values()) {
            String message = code.userMessage();
            if (code.retryable()) {
                assertTrue(message.contains("It is tried again"), code + ": " + message);
            } else {
                assertFalse(message.contains("It is tried again"), code + ": " + message);
                assertTrue(message.contains("not tried again"), code + ": " + message);
            }
        }
    }
}
