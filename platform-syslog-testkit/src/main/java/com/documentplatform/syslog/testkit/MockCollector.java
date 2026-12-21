package com.documentplatform.syslog.testkit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A syslog collector on 127.0.0.1 for tests: TLS (RFC 5425), TCP with octet counting or line feed (RFC 6587) or UDP
 * (RFC 5426). It checks the framing of every message and records the messages in the order they came.
 *
 * <p>Switches: {@link #stop()} and {@link #restart()} (down and up on the same port), {@link #pauseReading()} (a
 * collector that stops reading, so the sender's writes block), {@link #closeConnections()} (the collector closes
 * every open connection), and a server that requires a client certificate ({@link #tlsRequiringClient}).
 */
public final class MockCollector implements AutoCloseable {

    private enum Kind { TCP, TCP_LF, UDP, TLS, TLS_CLIENT }

    /** The lowest port a collector takes; it takes one below the machine's ephemeral (client) range. */
    private static final int LOWEST_PORT = 20000;

    private final Kind kind;
    private final SSLContext ssl;
    private final List<String> messages = new CopyOnWriteArrayList<>();
    private final List<String> framingErrors = new CopyOnWriteArrayList<>();
    private final List<String> clientCertificates = new CopyOnWriteArrayList<>();
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    private final AtomicInteger connections = new AtomicInteger();
    private volatile boolean paused;
    private volatile int port;
    private volatile ServerSocket server;
    private volatile DatagramSocket datagrams;
    /** Taken to close the listener and to record a new connection, so none accepted around a stop survives it. */
    private final Object accepting = new Object();

    private MockCollector(Kind kind, SSLContext ssl) {
        this.kind = kind;
        this.ssl = ssl;
    }

    public static MockCollector tcp() {
        return new MockCollector(Kind.TCP, null);
    }

    public static MockCollector tcpLineFeed() {
        return new MockCollector(Kind.TCP_LF, null);
    }

    public static MockCollector udp() {
        return new MockCollector(Kind.UDP, null);
    }

    /** TLS with the server certificate of {@code serverContext}. */
    public static MockCollector tls(SSLContext serverContext) {
        return new MockCollector(Kind.TLS, serverContext);
    }

    /** TLS that requires a client certificate the context trusts. */
    public static MockCollector tlsRequiringClient(SSLContext serverContext) {
        return new MockCollector(Kind.TLS_CLIENT, serverContext);
    }

    /**
     * Starts on a free port (the first time) or on the same port again. The first port is taken below the machine's
     * ephemeral range, from which clients get their own local ports: so while the collector is stopped, no client is
     * given its port, nor connects to itself on it (which Linux allows on a free port in its own range). When the
     * machine leaves no room below its range, any free port is taken.
     */
    public synchronized MockCollector start() throws IOException {
        if (port != 0) {
            listen(port);
            return this;
        }
        int below = firstClientPort();
        java.util.Random random = new java.util.Random();
        for (int i = 0; i < 50 && below > LOWEST_PORT; i++) {
            try {
                listen(LOWEST_PORT + random.nextInt(below - LOWEST_PORT));
                return this;
            } catch (IOException taken) {
                // in use or reserved: try another
            }
        }
        listen(0);
        return this;
    }

    /** The first port of the machine's ephemeral range: Linux's setting, else 32768 (the lowest common default). */
    private static int firstClientPort() {
        java.nio.file.Path range = java.nio.file.Path.of("/proc/sys/net/ipv4/ip_local_port_range");
        try {
            if (java.nio.file.Files.isReadable(range)) {
                // readAllLines, not readString: the JDK trusts a /proc file's reported size, which is wrong there
                return Integer.parseInt(java.nio.file.Files.readAllLines(range).get(0).trim().split("\\s+")[0]);
            }
        } catch (IOException | RuntimeException unreadable) {
            // the common default below
        }
        return 32768;
    }

    private void listen(int on) throws IOException {
        InetAddress local = InetAddress.getLoopbackAddress();
        if (kind == Kind.UDP) {
            datagrams = new DatagramSocket(on, local);
            port = datagrams.getLocalPort();
            io("receive", this::receive);
            return;
        }
        ServerSocket s;
        if (ssl != null) {
            SSLServerSocket t = (SSLServerSocket) ssl.getServerSocketFactory().createServerSocket(on, 50, local);
            t.setNeedClientAuth(kind == Kind.TLS_CLIENT);
            s = t;
        } else {
            s = new ServerSocket();
            s.setReuseAddress(true);
            try {
                s.bind(new java.net.InetSocketAddress(local, on), 50);
            } catch (IOException e) {
                close(s);
                throw e;
            }
        }
        server = s;
        port = s.getLocalPort();
        io("accept", () -> accept(s));
    }

    public int port() {
        return port;
    }

    /**
     * Down: stops listening and closes every connection, including one accepted as the listener closes. A connect is
     * then refused until {@link #restart()}, which listens on the same port again.
     */
    public synchronized void stop() {
        down();
    }

    private void down() {
        synchronized (accepting) {
            close(server);
            server = null;
        }
        if (datagrams != null) datagrams.close();
        closeConnections();
    }

    public void restart() throws IOException {
        start();
    }

    /** Stops reading from every connection, so the sender's writes fill the socket buffers and block. */
    public void pauseReading() {
        paused = true;
    }

    public void resumeReading() {
        paused = false;
    }

    /** Closes every open connection; the collector keeps listening. */
    public void closeConnections() {
        for (Socket s : open) close(s);
        open.clear();
    }

    /** Connections accepted since start. */
    public int connections() {
        return connections.get();
    }

    public List<String> messages() {
        return List.copyOf(messages);
    }

    /** Descriptions of frames that broke the framing rules; empty when every frame was right. */
    public List<String> framingErrors() {
        return List.copyOf(framingErrors);
    }

    /** The subject of each client certificate presented (never the key). */
    public List<String> clientCertificates() {
        return List.copyOf(clientCertificates);
    }

    /** Waits until at least {@code n} messages came, then returns all of them. */
    public List<String> awaitMessages(int n, Duration wait) throws InterruptedException {
        long end = System.nanoTime() + wait.toNanos();
        while (messages.size() < n) {
            if (System.nanoTime() > end) {
                throw new AssertionError("expected " + n + " syslog messages, got " + messages.size());
            }
            Thread.sleep(10);
        }
        return messages();
    }

    @Override
    public synchronized void close() {
        down();
    }

    private void accept(ServerSocket s) {
        while (!s.isClosed()) {
            try {
                Socket c = s.accept();
                synchronized (accepting) {
                    if (s.isClosed()) {
                        close(c);
                        return;
                    }
                    open.add(c);
                }
                connections.incrementAndGet();
                io("read", () -> read(c));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void read(Socket c) {
        try (c; InputStream in = c.getInputStream()) {
            if (c instanceof SSLSocket t) {
                t.startHandshake();
                try {
                    for (Certificate cert : t.getSession().getPeerCertificates()) {
                        clientCertificates.add(((X509Certificate) cert).getSubjectX500Principal().getName());
                        break;
                    }
                } catch (javax.net.ssl.SSLPeerUnverifiedException none) {
                    // no client certificate
                }
            }
            while (true) {
                while (paused) Thread.sleep(10);
                String m = kind == Kind.TCP_LF ? readLine(in) : readCounted(in);
                if (m == null) return;
                messages.add(m);
            }
        } catch (IOException | InterruptedException e) {
            // the connection ended
        } finally {
            open.remove(c);
        }
    }

    private String readCounted(InputStream in) throws IOException {
        int length = 0;
        int digits = 0;
        int b;
        while ((b = in.read()) != ' ') {
            if (b < 0) {
                if (digits > 0) framingErrors.add("stream ended inside a length");
                return null;
            }
            if (b < '0' || b > '9' || digits == 0 && b == '0' || digits >= 5) {
                framingErrors.add("not an octet count");
                return null;
            }
            length = length * 10 + (b - '0');
            digits++;
        }
        if (digits == 0) {
            framingErrors.add("empty octet count");
            return null;
        }
        byte[] body = in.readNBytes(length);
        if (body.length < length) {
            framingErrors.add("stream ended inside a message");
            return null;
        }
        return new String(body, StandardCharsets.US_ASCII);
    }

    private String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != '\n') {
            if (b < 0) {
                if (line.size() > 0) framingErrors.add("stream ended inside a line");
                return null;
            }
            line.write(b);
        }
        return line.toString(StandardCharsets.US_ASCII);
    }

    private void receive() {
        DatagramSocket s = datagrams;
        byte[] buf = new byte[65_535];
        while (!s.isClosed()) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                s.receive(p);
                messages.add(new String(p.getData(), 0, p.getLength(), StandardCharsets.US_ASCII));
            } catch (IOException e) {
                return;
            }
        }
    }

    /**
     * Each blocking socket call on its own platform thread. Closing a socket on which a virtual thread is blocked
     * only takes effect once that thread wakes, so a stopped collector could go on taking connections; a platform
     * thread's blocked call ends with the close.
     */
    private static void io(String what, Runnable task) {
        Thread.ofPlatform().daemon().name("mock-collector-" + what).start(task);
    }

    private static void close(java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (IOException ignored) {
            // closing anyway
        }
    }

    @Override
    public String toString() {
        return "MockCollector[" + kind + " 127.0.0.1:" + port + "]";
    }

}
