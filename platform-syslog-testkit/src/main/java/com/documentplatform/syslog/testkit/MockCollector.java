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
    /** While stopped: a bound socket that does not listen, so the port stays ours and connects are refused. */
    private volatile Socket holder;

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

    /** Starts on a free port (the first time) or on the same port again. */
    public synchronized MockCollector start() throws IOException {
        release();
        InetAddress local = InetAddress.getLoopbackAddress();
        if (kind == Kind.UDP) {
            datagrams = new DatagramSocket(port, local);
            port = datagrams.getLocalPort();
            Thread.ofVirtual().start(this::receive);
            return this;
        }
        ServerSocket s;
        if (ssl != null) {
            SSLServerSocket t = (SSLServerSocket) ssl.getServerSocketFactory().createServerSocket(port, 50, local);
            t.setNeedClientAuth(kind == Kind.TLS_CLIENT);
            s = t;
        } else {
            s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new java.net.InetSocketAddress(local, port), 50);
        }
        server = s;
        port = s.getLocalPort();
        Thread.ofVirtual().start(() -> accept(s));
        return this;
    }

    public int port() {
        return port;
    }

    /**
     * Down: stops listening and closes every connection. The port stays this collector's for {@link #restart()}: a
     * TCP or TLS collector keeps it bound without listening, so a connect is refused and nothing else on the machine
     * takes the port (nor a client connecting to itself, which Linux allows on a free port in its ephemeral range).
     */
    public synchronized void stop() {
        down();
        if (kind == Kind.UDP || holder != null || port == 0) return;
        Socket s = new Socket();
        try {
            s.setReuseAddress(true);
            s.bind(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port));
            holder = s;
        } catch (IOException e) {
            close(s);
            throw new java.io.UncheckedIOException("the stopped collector could not keep port " + port, e);
        }
    }

    private void down() {
        close(server);
        server = null;
        if (datagrams != null) datagrams.close();
        closeConnections();
    }

    private void release() {
        close(holder);
        holder = null;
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
        release();
    }

    private void accept(ServerSocket s) {
        while (!s.isClosed()) {
            try {
                Socket c = s.accept();
                open.add(c);
                connections.incrementAndGet();
                Thread.ofVirtual().start(() -> read(c));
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
