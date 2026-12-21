package com.documentplatform.syslog.testkit;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.BindException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A stopped collector keeps its port until {@link MockCollector#restart()}: nothing else on the machine takes it, and
 * a client that connects in the meantime is refused, never connected to something else (nor to itself, which a
 * Linux client can do on a free port in its own ephemeral range).
 */
class MockCollectorTest {

    static final InetSocketAddress at(int port) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
    }

    @Test
    void a_stopped_collector_keeps_its_port_and_refuses_connections() throws Exception {
        try (MockCollector c = MockCollector.tcp().start()) {
            int port = c.port();
            c.stop();

            try (ServerSocket other = new ServerSocket()) {
                other.setReuseAddress(false);
                assertThrows(BindException.class, () -> other.bind(at(port)), "the port is still the collector's");
            }
            try (Socket s = new Socket()) {
                assertThrows(ConnectException.class, () -> s.connect(at(port), 2000), "a stopped collector refuses");
            }
        }
    }

    @Test
    void a_restarted_collector_listens_on_the_same_port_again() throws Exception {
        try (MockCollector c = MockCollector.tcpLineFeed().start()) {
            int port = c.port();
            c.stop();
            c.restart();
            assertEquals(port, c.port());
            try (Socket s = new Socket()) {
                s.connect(at(port), 2000);
                OutputStream out = s.getOutputStream();
                out.write("<14>1 - - - - - - after restart\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
                assertEquals(1, c.awaitMessages(1, Duration.ofSeconds(10)).size());
            }
        }
    }

    @Test
    void stopping_twice_and_closing_a_stopped_collector_are_harmless() throws IOException {
        MockCollector c = MockCollector.tcp().start();
        int port = c.port();
        c.stop();
        c.stop();
        c.close();
        try (ServerSocket other = new ServerSocket()) {
            other.bind(at(port));
        }
    }
}
