package com.documentplatform.syslog;

import com.documentplatform.syslog.testkit.MockCollector;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whatever an app puts into an event, an e-mail address, a sentence, a name or a secret-looking token never reaches
 * the collector. (A random secret shaped exactly like an opaque ID cannot be told apart from one: the app passes IDs.)
 */
class NoValuesTest {

    static final List<String> PLANTED = List.of("pat.doe@example.com", "The tenant owes 1200 dollars",
            "ghp_abcdefghijklmnopqrstuvwxyz0123456789", "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.abc", "Pat Doe", "12 High Street", "line\nbreak", "quote\"d",
            "x".repeat(65));

    @Test
    void no_planted_value_reaches_the_collector_through_any_param_kind() throws Exception {
        try (MockCollector c = MockCollector.tcp().start();
             Syslog s = Syslog.start(SendingTest.settings(SendingTest.ON_PREMISES,
                     Destination.tcp("local", "127.0.0.1", c.port()).withAllowPlain(true)),
                     List.of(EventTypesTest.SIGN_IN_REFUSED))) {
            int refused = 0;
            for (String planted : PLANTED) {
                for (String param : List.of("entity", "user", "code", "method", "attempts", "at")) {
                    assertTrue(s.send(EventTypesTest.complete().with(param, planted)).isPresent(), param);
                    refused++;
                }
            }
            s.send(EventTypesTest.complete());
            List<String> got = c.awaitMessages(1, Duration.ofSeconds(10));
            Thread.sleep(200);
            assertEquals(1, c.messages().size());
            for (String m : got) for (String planted : PLANTED) assertFalse(m.contains(planted), m);
            assertEquals(refused, Await.status(s, "local").refused());
        }
    }
}
