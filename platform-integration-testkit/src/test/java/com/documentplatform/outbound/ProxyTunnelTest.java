package com.documentplatform.outbound;

import com.documentplatform.integration.testkit.MockProxy;
import com.documentplatform.notifications.inmemory.InMemorySecretResolver;
import com.documentplatform.notifications.secret.SecretRef;
import com.documentplatform.notifications.secret.SecretResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** A plain socket to a host and port, through the installation's proxy or directly, after the address check. */
class ProxyTunnelTest {

    static final Duration WAIT = Duration.ofSeconds(3);
    static final SecretRef PROXY_PASSWORD = SecretRef.of("int/5f0c8a52-2f7e-4c1b-9d6e-0a1b2c3d4e5f/proxy-password");

    private Echo echo;
    private MockProxy proxy;
    private final InMemorySecretResolver secrets = new InMemorySecretResolver();

    @BeforeEach
    void start() throws IOException {
        echo = new Echo();
        proxy = MockProxy.start();
    }

    @AfterEach
    void stop() throws IOException {
        echo.close();
        proxy.close();
    }

    private static Installation internal() {
        return Installation.onPremises().withInternalAddresses(true);
    }

    private ProxySettings viaMock() {
        return ProxySettings.of(proxy.host(), proxy.port());
    }

    @Test
    void withoutProxyTheSocketGoesToTheCheckedAddressAndTheNameIsLookedUpOnce() throws Exception {
        AtomicInteger lookups = new AtomicInteger();
        AddressGuard guard = new AddressGuard(true, host -> {
            // A second lookup would point elsewhere: the tunnel must use the first answer.
            return lookups.incrementAndGet() == 1 ? new InetAddress[]{InetAddress.getLoopbackAddress()}
                    : new InetAddress[]{InetAddress.getByName("10.9.9.9")};
        });
        try (Socket s = ProxyTunnel.open(internal(), guard, secrets, "echo.example", echo.port(), WAIT)) {
            assertEquals("ping", roundTrip(s, "ping"));
        }
        assertEquals(1, lookups.get());
        assertTrue(proxy.targets().isEmpty());
    }

    @Test
    void throughTheProxyItAsksForTheHostByNameAndCarriesBytesBothWays() throws Exception {
        try (Socket s = ProxyTunnel.open(internal().withProxy(viaMock()), secrets, "localhost", echo.port(), WAIT)) {
            assertEquals("hello through the tunnel", roundTrip(s, "hello through the tunnel"));
        }
        assertEquals(List.of("localhost:" + echo.port()), proxy.targets());
    }

    @Test
    void theProxySignInIsSentOnTheConnect() throws Exception {
        proxy.requireBasic("svc-proxy", "proxy-pass-1");
        secrets.put(PROXY_PASSWORD, "proxy-pass-1");
        Installation i = internal().withProxy(viaMock().withSignIn("svc-proxy", PROXY_PASSWORD));
        try (Socket s = ProxyTunnel.open(i, secrets, "localhost", echo.port(), WAIT)) {
            assertEquals("signed in", roundTrip(s, "signed in"));
        }
        assertEquals(1, proxy.signInsAccepted());
        assertEquals(0, proxy.signInsRefused());
    }

    @Test
    void aWrongProxyPasswordIsTheProxySignInRefusal() {
        proxy.requireBasic("svc-proxy", "proxy-pass-1");
        secrets.put(PROXY_PASSWORD, "wrong-pass");
        Installation i = internal().withProxy(viaMock().withSignIn("svc-proxy", PROXY_PASSWORD));
        assertCode(OutboundCode.OUT_PROXY_SIGN_IN_REFUSED, () -> ProxyTunnel.open(i, secrets, "localhost",
                echo.port(), WAIT));
        assertEquals(1, proxy.signInsRefused());
    }

    @Test
    void aMissingOrUnreadableProxyPasswordStopsBeforeAnythingIsSent() {
        Installation i = internal().withProxy(viaMock().withSignIn("svc-proxy", PROXY_PASSWORD));
        assertCode(OutboundCode.OUT_SECRET_NOT_FOUND, () -> ProxyTunnel.open(i, secrets, "localhost",
                echo.port(), WAIT));
        SecretResolver down = ref -> {
            throw new IllegalStateException("secret store down");
        };
        assertCode(OutboundCode.OUT_SECRET_UNAVAILABLE, () -> ProxyTunnel.open(i, down, "localhost",
                echo.port(), WAIT));
        assertTrue(proxy.targets().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> ProxyTunnel.open(i, null, "localhost", echo.port(), WAIT));
    }

    @Test
    void aProxyThatRefusesTheTunnel() {
        proxy.refuse(true);
        assertCode(OutboundCode.OUT_PROXY_REFUSED, () -> ProxyTunnel.open(internal().withProxy(viaMock()), secrets,
                "localhost", echo.port(), WAIT));
    }

    @Test
    void aBypassedHostGoesDirectly() throws Exception {
        Installation i = internal().withProxy(new ProxySettings(proxy.host(), proxy.port(), List.of("localhost")));
        try (Socket s = ProxyTunnel.open(i, secrets, "localhost", echo.port(), WAIT)) {
            assertEquals("direct", roundTrip(s, "direct"));
        }
        assertTrue(proxy.targets().isEmpty());
    }

    @Test
    void blockedAddressesAreRefusedBeforeAnyConnectionWithOrWithoutTheProxy() {
        Installation strict = Installation.onPremises().withProxy(viaMock());
        assertCode(OutboundCode.OUT_ADDRESS_BLOCKED, () -> ProxyTunnel.open(strict, secrets, "169.254.169.254", 80,
                WAIT));
        assertCode(OutboundCode.OUT_ADDRESS_BLOCKED, () -> ProxyTunnel.open(strict, secrets, "metadata.google.internal",
                80, WAIT));
        assertCode(OutboundCode.OUT_ADDRESS_BLOCKED, () -> ProxyTunnel.open(strict, secrets, "127.0.0.1",
                echo.port(), WAIT));
        assertCode(OutboundCode.OUT_ADDRESS_BLOCKED, () -> ProxyTunnel.open(Installation.onPremises(), secrets,
                "127.0.0.1", echo.port(), WAIT));
        assertTrue(proxy.targets().isEmpty());
    }

    @Test
    void nothingListeningIsCantConnect() throws IOException {
        int closed;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closed = s.getLocalPort();
        }
        int closedPort = closed;
        assertCode(OutboundCode.OUT_CANT_CONNECT, () -> ProxyTunnel.open(internal(), secrets, "127.0.0.1",
                closedPort, WAIT));
        assertCode(OutboundCode.OUT_CANT_CONNECT, () -> ProxyTunnel.open(
                internal().withProxy(ProxySettings.of("127.0.0.1", closedPort)), secrets, "localhost", echo.port(),
                WAIT));
    }

    @Test
    void aProxyThatNeverAnswersTheConnectIsAConnectTimeout() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread t = Thread.ofVirtual().start(() -> {
                try (Socket held = silent.accept()) {
                    Thread.sleep(5_000);
                } catch (Exception ignored) {
                    // closed by the test
                }
            });
            long started = System.nanoTime();
            assertCode(OutboundCode.OUT_CONNECT_TIMEOUT, () -> ProxyTunnel.open(
                    internal().withProxy(ProxySettings.of("127.0.0.1", silent.getLocalPort())), secrets, "localhost",
                    echo.port(), Duration.ofMillis(500)));
            assertTrue(Duration.ofNanos(System.nanoTime() - started).compareTo(Duration.ofSeconds(3)) < 0);
            t.interrupt();
        }
    }

    @Test
    void bytesTheServerSendsRightAfterTheProxyAnswerBelongToTheTunnel() throws Exception {
        // An SMTP server greets first: its greeting may come in the same packet as the proxy's 200.
        try (ServerSocket fake = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread.ofVirtual().start(() -> {
                try (Socket c = fake.accept()) {
                    readHead(c.getInputStream());
                    c.getOutputStream().write(("HTTP/1.1 200 Connection established\r\nVia: test\r\n\r\n"
                            + "220 mail.example ready\r\n").getBytes(StandardCharsets.US_ASCII));
                    c.getOutputStream().flush();
                    Thread.sleep(1_000);
                } catch (Exception ignored) {
                    // test over
                }
            });
            try (Socket s = ProxyTunnel.open(internal().withProxy(ProxySettings.of("127.0.0.1", fake.getLocalPort())),
                    secrets, "mail.example", 587, WAIT)) {
                assertEquals("220 mail.example ready", readLine(s.getInputStream()));
                assertEquals(0, s.getSoTimeout(), "the tunnel's own timeout is not left on the socket");
            }
        }
    }

    @Test
    void anOversizedOrBrokenProxyAnswerIsARefusal() throws Exception {
        for (String answer : List.of("HTTP/1.1 200 OK\r\nX: " + "a".repeat(20_000) + "\r\n\r\n", "garbage\r\n\r\n")) {
            try (ServerSocket fake = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                Thread.ofVirtual().start(() -> {
                    try (Socket c = fake.accept()) {
                        readHead(c.getInputStream());
                        c.getOutputStream().write(answer.getBytes(StandardCharsets.US_ASCII));
                        c.getOutputStream().flush();
                        Thread.sleep(500);
                    } catch (Exception ignored) {
                        // test over
                    }
                });
                assertCode(OutboundCode.OUT_PROXY_REFUSED, () -> ProxyTunnel.open(
                        internal().withProxy(ProxySettings.of("127.0.0.1", fake.getLocalPort())), secrets,
                        "mail.example", 587, WAIT));
            }
        }
    }

    @Test
    void aHostThatCouldBreakTheConnectLineIsRefusedAndBadArgumentsAreProgrammingErrors() {
        Installation i = internal().withProxy(viaMock());
        assertCode(OutboundCode.OUT_HOST_UNKNOWN, () -> ProxyTunnel.open(i, secrets,
                "mail.example\r\nX-Injected: 1", 587, WAIT));
        assertCode(OutboundCode.OUT_HOST_UNKNOWN, () -> ProxyTunnel.open(i, secrets, "mail example", 587, WAIT));
        assertTrue(proxy.targets().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> ProxyTunnel.open(i, secrets, "localhost", 0, WAIT));
        assertThrows(IllegalArgumentException.class, () -> ProxyTunnel.open(i, secrets, "localhost", 70000, WAIT));
        assertThrows(IllegalArgumentException.class, () -> ProxyTunnel.open(i, secrets, "localhost", 25,
                Duration.ZERO));
    }

    @Test
    void anIpv6LiteralIsBracketedOnTheConnectLine() throws Exception {
        try (ServerSocket fake = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            StringBuilder seen = new StringBuilder();
            Thread t = Thread.ofVirtual().start(() -> {
                try (Socket c = fake.accept()) {
                    seen.append(readHead(c.getInputStream()).lines().findFirst().orElse(""));
                    c.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                    c.getOutputStream().flush();
                } catch (Exception ignored) {
                    // test over
                }
            });
            try (Socket s = ProxyTunnel.open(internal().withProxy(ProxySettings.of("127.0.0.1", fake.getLocalPort())),
                    secrets, "[::1]", 587, WAIT)) {
                t.join(2_000);
            }
            assertEquals("CONNECT [::1]:587 HTTP/1.1", seen.toString());
        }
    }

    private static void assertCode(OutboundCode expected, Opener open) {
        Outbound.Failure f = assertThrows(Outbound.Failure.class, open::open);
        assertEquals(expected, f.code());
    }

    @FunctionalInterface
    interface Opener {
        Socket open() throws Exception;
    }

    private static String roundTrip(Socket s, String text) throws IOException {
        s.setSoTimeout(3_000);
        OutputStream out = s.getOutputStream();
        out.write((text + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
        return readLine(s.getInputStream());
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0 && c != '\n') {
            if (c != '\r') b.append((char) c);
        }
        return b.toString();
    }

    private static String readHead(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            b.append((char) c);
            if (b.length() >= 4 && b.substring(b.length() - 4).equals("\r\n\r\n")) break;
        }
        return b.toString();
    }

    /** Sends every line back. */
    static final class Echo implements AutoCloseable {
        private final ServerSocket server = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());

        Echo() throws IOException {
            Thread.ofVirtual().start(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket c = server.accept();
                        Thread.ofVirtual().start(() -> {
                            try (c) {
                                c.getInputStream().transferTo(c.getOutputStream());
                            } catch (IOException ignored) {
                                // the client went
                            }
                        });
                    } catch (IOException e) {
                        return;
                    }
                }
            });
        }

        int port() {
            return server.getLocalPort();
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }
}
