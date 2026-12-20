package com.documentplatform.syslog;

import java.time.Duration;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.fail;

final class Await {

    private Await() {
    }

    static void until(BooleanSupplier condition, Duration wait, String what) {
        long end = System.nanoTime() + wait.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) fail("waited " + wait + " for " + what);
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("interrupted");
            }
        }
    }

    static DestinationStatus status(Syslog s, String destination) {
        return s.destinations().stream().filter(d -> d.name().equals(destination)).findFirst().orElseThrow();
    }

    static SyslogCode lastCode(Syslog s, String destination, Duration wait) {
        until(() -> status(s, destination).lastCode() != null, wait, "a code on " + destination);
        return status(s, destination).lastCode();
    }
}
