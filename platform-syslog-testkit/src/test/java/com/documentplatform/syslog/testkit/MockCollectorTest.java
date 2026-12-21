package com.documentplatform.syslog.testkit;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.SocketException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A stopped collector is down at once: a client that connects is refused (by a refusal or a reset), and one connected
 * around the stop is dropped. Two causes made it otherwise:
 * <ul>
 *   <li>closing a listener on which a virtual thread is blocked in accept only takes effect once that thread wakes, so
 *       the collector went on taking connections after a stop;</li>
 *   <li>a port from the machine's ephemeral range can be given to a client as its own, which then connects to itself
 *       on it (Linux), so the collector's port lies below that range.</li>
 * </ul>
 */
class MockCollectorTest {

    static InetSocketAddress at(int port) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
    }

    /** The first port the machine gives clients: Linux's setting, else the lowest default of the common systems. */
    static int firstClientPort() throws IOException {
        Path range = Path.of("/proc/sys/net/ipv4/ip_local_port_range");
        if (!Files.isReadable(range)) return 32768;
        return Integer.parseInt(Files.readAllLines(range).get(0).trim().split("\\s+")[0]);
    }

    @Test
    void a_collectors_port_is_never_a_port_the_machine_gives_clients() throws Exception {
        int first = firstClientPort();
        for (MockCollector c : new MockCollector[] {MockCollector.tcp(), MockCollector.tcpLineFeed(),
                MockCollector.udp()}) {
            try (c) {
                c.start();
                assertTrue(c.port() > 1023 && c.port() < first, c + " is below " + first);
            }
        }
    }

    @Test
    void a_stopped_collector_refuses_connections() throws Exception {
        try (MockCollector c = MockCollector.tcp().start()) {
            int port = c.port();
            c.stop();
            for (int i = 0; i < 50; i++) {
                try (Socket s = new Socket()) {
                    assertThrows(SocketException.class, () -> s.connect(at(port), 2000), "attempt " + i + ": refused");
                }
            }
        }
    }

    /**
     * The case of a real sender: a client connects and the collector stops at once. The client's connect completes
     * before the collector's accept thread has taken the connection, so a connection accepted around the stop must
     * not survive it, and a new connect must be refused. Repeated, because it is a race.
     */
    @Test
    void a_collector_stopped_right_after_a_client_connects_refuses_and_drops_the_client() throws Exception {
        for (int i = 0; i < 200; i++) {
            try (MockCollector c = MockCollector.tcp().start(); Socket client = new Socket()) {
                int port = c.port();
                client.connect(at(port), 2000);

                c.stop();

                try (Socket s = new Socket()) {
                    assertThrows(SocketException.class, () -> s.connect(at(port), 2000), "round " + i + ": refused");
                }
                client.setSoTimeout(5000);
                assertThrows(IOException.class, () -> {
                    if (client.getInputStream().read() < 0) throw new IOException("ended");
                }, "round " + i + ": the connected client learns the collector is gone");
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
