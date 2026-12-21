package com.documentplatform.syslog;

import com.documentplatform.monitoring.CheckState;
import com.documentplatform.monitoring.DependencyCheck;
import com.documentplatform.monitoring.Verdict;
import com.documentplatform.syslog.monitoring.SyslogChecks;
import com.documentplatform.syslog.testkit.MockCollector;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SyslogCheckTest {

    static final Duration WAIT = Duration.ofSeconds(10);

    @Test
    void one_check_per_destination_never_required_unless_set() {
        try (Syslog s = Syslog.start(SendingTest.settings(SendingTest.ON_PREMISES,
                Destination.tls("siem", "localhost", 6514), Destination.tls("backup", "localhost", 6515)
                        .withRequired(true)), List.of())) {
            List<DependencyCheck> checks = SyslogChecks.of(s);
            assertEquals(List.of("syslog:siem", "syslog:backup"), checks.stream().map(DependencyCheck::name).toList());
            assertFalse(checks.get(0).requiredAtStartup());
            assertTrue(checks.get(1).requiredAtStartup());
        }
    }

    @Test
    void working_while_connected_and_having_problems_while_reconnecting() throws Exception {
        try (MockCollector c = MockCollector.tcp().start();
             Syslog s = Syslog.start(SendingTest.settings(SendingTest.ON_PREMISES,
                     BackPressureTest.fast("local", c.port())), List.of(EventTypesTest.SIGN_IN_REFUSED))) {
            DependencyCheck check = SyslogChecks.of(s).get(0);
            Await.until(() -> Await.status(s, "local").connected(), WAIT, "connected");
            assertEquals(CheckState.WORKING, check.check().state());
            c.stop();
            // A write to a peer that has just closed can still succeed: the kernel takes it before the reset comes
            // back. So keep sending while the sender still thinks it is connected; one write then fails for sure.
            Await.until(() -> {
                DestinationStatus status = Await.status(s, "local");
                if (status.connected()) s.send(EventTypesTest.complete());
                return status.lastCode() == SyslogCode.SYS_COLLECTOR_UNREACHABLE;
            }, WAIT, "unreachable");
            Verdict v = check.check();
            assertEquals(CheckState.HAVING_PROBLEMS, v.state());
            assertEquals(SyslogCode.SYS_COLLECTOR_UNREACHABLE, v.code());
        }
    }

    @Test
    void down_when_the_address_is_refused_since_that_does_not_fix_itself() throws Exception {
        try (Syslog s = Syslog.start(SendingTest.settings(SendingTest.ON_PREMISES,
                Destination.tls("a", "169.254.169.254", 6514)), List.of())) {
            Await.lastCode(s, "a", WAIT);
            Verdict v = SyslogChecks.of(s).get(0).check();
            assertEquals(CheckState.DOWN, v.state());
            assertEquals(SyslogCode.SYS_ADDRESS_REFUSED, v.code());
        }
    }

    @Test
    void having_problems_after_events_were_dropped() throws Exception {
        try (MockCollector c = MockCollector.tcp().start()) {
            int port = c.port();
            c.stop();
            try (Syslog s = Syslog.start(SendingTest.settings(SendingTest.ON_PREMISES,
                    BackPressureTest.fast("local", port).withBufferEvents(100)), List.of(EventTypesTest.SIGN_IN_REFUSED))) {
                for (int i = 0; i < 150; i++) s.send(EventTypesTest.complete());
                c.restart();
                c.awaitMessages(101, WAIT);
                Await.until(() -> Await.status(s, "local").buffered() == 0, WAIT, "drained");
                Verdict v = SyslogChecks.of(s).get(0).check();
                assertEquals(CheckState.HAVING_PROBLEMS, v.state());
                assertEquals(SyslogCode.SYS_EVENTS_DROPPED, v.code());
            }
        }
    }
}
