package com.documentplatform.syslog;

import com.documentplatform.syslog.testkit.MockCollector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackPressureTest {

    static final Duration WAIT = Duration.ofSeconds(15);
    static final Pattern SEQ = Pattern.compile("sequenceId=\"(\\d+)\"");

    final List<AutoCloseable> open = new ArrayList<>();

    @AfterEach
    void close() throws Exception {
        for (AutoCloseable c : open.reversed()) c.close();
    }

    <T extends AutoCloseable> T keep(T c) {
        open.add(c);
        return c;
    }

    static Destination fast(String name, int port) {
        return Destination.tcp(name, "127.0.0.1", port).withAllowPlain(true)
                .withReconnect(Duration.ofMillis(20), Duration.ofMillis(100));
    }

    Syslog start(Destination... d) {
        return keep(Syslog.start(SendingTest.settings(SendingTest.ON_PREMISES, d),
                List.of(EventTypesTest.SIGN_IN_REFUSED)));
    }

    static long seq(String message) {
        Matcher m = SEQ.matcher(message);
        assertTrue(m.find(), message);
        return Long.parseLong(m.group(1));
    }

    @Test
    void events_wait_while_the_collector_is_down_and_arrive_in_order_when_it_is_back() throws Exception {
        MockCollector c = keep(MockCollector.tcp().start());
        int port = c.port();
        c.stop();
        Syslog s = start(fast("local", port));
        for (int i = 0; i < 30; i++) assertTrue(s.send(EventTypesTest.complete().with("attempts", i)).isEmpty());
        Await.until(() -> Await.status(s, "local").lastCode() == SyslogCode.SYS_COLLECTOR_UNREACHABLE, WAIT,
                "unreachable");
        assertEquals(30, Await.status(s, "local").buffered());

        c.restart();
        List<String> got = c.awaitMessages(30, WAIT);
        for (int i = 0; i < 30; i++) assertEquals(i + 1, seq(got.get(i)));
        assertEquals(0, Await.status(s, "local").dropped());
    }

    @Test
    void a_full_buffer_drops_the_newest_and_the_gap_is_the_first_message_when_writing_again() throws Exception {
        MockCollector c = keep(MockCollector.tcp().start());
        int port = c.port();
        c.stop();
        Syslog s = start(fast("local", port).withBufferEvents(100));
        Await.until(() -> Await.status(s, "local").lastCode() != null, WAIT, "a first failed connect");
        for (int i = 0; i < 130; i++) s.send(EventTypesTest.complete().with("attempts", i));
        assertEquals(30, Await.status(s, "local").dropped());

        c.restart();
        List<String> got = c.awaitMessages(101, WAIT);
        String notice = got.get(0);
        assertTrue(notice.contains(" SYS_EVENTS_DROPPED "), notice);
        assertTrue(notice.contains("count=\"30\" firstSequence=\"101\" lastSequence=\"130\""), notice);
        assertEquals(131, seq(notice));
        for (int i = 0; i < 100; i++) assertEquals(i + 1, seq(got.get(i + 1)), got.get(i + 1));
    }

    @Test
    void sending_never_waits_for_a_collector_that_stopped_reading() throws Exception {
        MockCollector c = keep(MockCollector.tcp().start());
        Syslog s = start(fast("local", c.port()).withBufferEvents(1000).withWriteTimeout(Duration.ofSeconds(30)));
        s.send(EventTypesTest.complete());
        c.awaitMessages(1, WAIT);
        c.pauseReading();
        long t0 = System.nanoTime();
        for (int i = 0; i < 50_000; i++) s.send(EventTypesTest.complete().with("attempts", i));
        long took = Duration.ofNanos(System.nanoTime() - t0).toMillis();
        assertTrue(took < 5_000, "50 000 sends took " + took + " ms");
        assertTrue(Await.status(s, "local").dropped() > 0);
    }

    @Test
    void one_destination_down_does_not_hold_up_the_other() throws Exception {
        MockCollector up = keep(MockCollector.tcp().start());
        MockCollector down = keep(MockCollector.tcp().start());
        int downPort = down.port();
        down.stop();
        Syslog s = start(fast("up", up.port()), fast("down", downPort));
        for (int i = 0; i < 20; i++) s.send(EventTypesTest.complete());
        assertEquals(20, up.awaitMessages(20, WAIT).size());
        assertEquals(20, Await.status(s, "down").buffered());
    }

    @Test
    void a_collector_that_closes_the_connection_is_reconnected() throws Exception {
        MockCollector c = keep(MockCollector.tcp().start());
        Syslog s = start(fast("local", c.port()));
        for (int i = 0; i < 5; i++) s.send(EventTypesTest.complete());
        c.awaitMessages(5, WAIT);
        c.closeConnections();
        Await.until(() -> !Await.status(s, "local").connected() || c.connections() > 1, WAIT, "the close seen");
        for (int i = 0; i < 5; i++) s.send(EventTypesTest.complete());
        assertEquals(10, c.awaitMessages(10, WAIT).size());
        assertTrue(c.connections() >= 2);
    }

    @Test
    void stopping_drains_what_is_buffered_then_counts_the_rest_as_dropped() throws Exception {
        MockCollector c = keep(MockCollector.tcp().start());
        Syslog s = start(fast("local", c.port()));
        for (int i = 0; i < 200; i++) s.send(EventTypesTest.complete());
        s.close();
        assertEquals(200, c.awaitMessages(200, WAIT).size());

        MockCollector gone = keep(MockCollector.tcp().start());
        int port = gone.port();
        gone.stop();
        Syslog t = Syslog.start(SendingTest.settings(SendingTest.ON_PREMISES,
                        fast("local", port).withDrainOnStop(Duration.ofMillis(200))),
                List.of(EventTypesTest.SIGN_IN_REFUSED));
        for (int i = 0; i < 10; i++) t.send(EventTypesTest.complete());
        long t0 = System.nanoTime();
        t.close();
        assertTrue(Duration.ofNanos(System.nanoTime() - t0).toMillis() < 3_000);
        assertEquals(10, Await.status(t, "local").dropped());
        assertTrue(t.send(EventTypesTest.complete()).isPresent(), "a stopped syslog refuses");
    }
}
