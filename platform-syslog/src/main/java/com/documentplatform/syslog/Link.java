package com.documentplatform.syslog;

import com.documentplatform.outbound.AddressGuard;
import com.documentplatform.outbound.Installation;
import com.documentplatform.outbound.OutboundCode;
import com.documentplatform.outbound.TrustBundle;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** One open connection to a collector: framed writes, closed on the first failure. */
abstract sealed class Link implements AutoCloseable {

    /** A connect that failed, with its code. */
    static final class Refused extends Exception {
        final SyslogCode code;

        Refused(SyslogCode code) {
            super(code.code(), null, false, false);
            this.code = code;
        }
    }

    /** How long a fresh TLS connection is read once: under TLS 1.3 a refused client certificate shows only then. */
    private static final int TLS_SETTLE_MILLIS = 300;
    private static final Pattern IPV4 = Pattern.compile("[0-9]{1,3}(\\.[0-9]{1,3}){3}");

    abstract void write(String message) throws IOException;

    abstract boolean open();

    @Override
    public abstract void close();

    /**
     * Opens a connection to the address the guard checked (never to a fresh lookup).
     *
     * @throws Refused {@code SYS_ADDRESS_REFUSED}, {@code SYS_COLLECTOR_UNREACHABLE} or {@code SYS_TLS_REFUSED}
     */
    static Link open(Destination d, Installation installation, ScheduledExecutorService timer) throws Refused {
        AddressGuard.Checked checked = new AddressGuard(installation.allowInternalAddresses())
                .checked(d.host(), false);
        if (checked.refused().isPresent()) {
            throw new Refused(checked.refused().get() == OutboundCode.OUT_HOST_UNKNOWN
                    ? SyslogCode.SYS_COLLECTOR_UNREACHABLE : SyslogCode.SYS_ADDRESS_REFUSED);
        }
        List<InetAddress> addresses = checked.addresses();
        if (d.transport() == Transport.UDP) return Datagram.open(addresses.get(0), d.port());
        Socket socket = connect(addresses, d);
        if (d.transport() == Transport.TCP) return new Stream(socket, d, timer);
        return new Stream(tls(socket, d, installation), d, timer);
    }

    private static Socket connect(List<InetAddress> addresses, Destination d) throws Refused {
        for (InetAddress a : addresses) {
            Socket s = new Socket();
            try {
                s.setTcpNoDelay(true);
                s.connect(new InetSocketAddress(a, d.port()), (int) d.connectTimeout().toMillis());
                return s;
            } catch (IOException e) {
                closeQuietly(s);
            }
        }
        throw new Refused(SyslogCode.SYS_COLLECTOR_UNREACHABLE);
    }

    private static Socket tls(Socket plain, Destination d, Installation installation) throws Refused {
        SSLSocket s = null;
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            KeyManager[] keys = d.clientCertificate() == null ? null
                    : new KeyManager[]{d.clientCertificate().keyManager()};
            ctx.init(keys, new TrustManager[]{TrustBundle.trustManager(installation.privateCaCertificates())}, null);
            String name = AddressGuard.normalise(d.host());
            s = (SSLSocket) ctx.getSocketFactory().createSocket(plain, name, d.port(), true);
            SSLParameters p = s.getSSLParameters();
            p.setProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
            p.setEndpointIdentificationAlgorithm("HTTPS");
            sniName(name).ifPresent(n -> p.setServerNames(List.of(new SNIHostName(n))));
            s.setSSLParameters(p);
            s.setSoTimeout((int) d.connectTimeout().toMillis());
            s.startHandshake();
            settle(s);
            return s;
        } catch (SSLException | GeneralSecurityException e) {
            closeQuietly(s != null ? s : plain);
            throw new Refused(SyslogCode.SYS_TLS_REFUSED);
        } catch (IOException e) {
            closeQuietly(s != null ? s : plain);
            throw new Refused(SyslogCode.SYS_COLLECTOR_UNREACHABLE);
        }
    }

    /** The name to send as SNI: a host name, never an address literal (RFC 6066 §3). */
    static Optional<String> sniName(String host) {
        String h = AddressGuard.normalise(host);
        return h.contains(":") || IPV4.matcher(h).matches() ? Optional.empty() : Optional.of(h);
    }

    /** A collector never sends data: a short read either times out (fine) or shows the server's refusal. */
    private static void settle(SSLSocket s) throws IOException {
        s.setSoTimeout(TLS_SETTLE_MILLIS);
        try {
            if (s.getInputStream().read() < 0) throw new SSLException("closed by the collector");
        } catch (SocketTimeoutException fine) {
            // the handshake stands
        }
        s.setSoTimeout(0);
    }

    static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
            // closing anyway
        }
    }

    /** TCP or TLS: framed writes, a write timeout, and a reader that notices the collector closing. */
    static final class Stream extends Link {
        private final Socket socket;
        private final OutputStream out;
        private final Framing framing;
        private final long writeTimeoutMillis;
        private final ScheduledExecutorService timer;
        private volatile boolean open = true;

        Stream(Socket socket, Destination d, ScheduledExecutorService timer) throws Refused {
            this.socket = socket;
            this.framing = d.framing();
            this.writeTimeoutMillis = d.writeTimeout().toMillis();
            this.timer = timer;
            try {
                this.out = socket.getOutputStream();
                InputStream in = socket.getInputStream();
                Thread.ofVirtual().name("syslog-" + d.name() + "-reader").start(() -> watch(in));
            } catch (IOException e) {
                closeQuietly(socket);
                throw new Refused(SyslogCode.SYS_COLLECTOR_UNREACHABLE);
            }
        }

        private void watch(InputStream in) {
            byte[] sink = new byte[256];
            try {
                while (in.read(sink) >= 0) {
                    // collectors send nothing; anything read is ignored
                }
            } catch (IOException ignored) {
                // the connection is gone either way
            }
            close();
        }

        @Override
        void write(String message) throws IOException {
            if (!open) throw new IOException("closed");
            byte[] body = message.getBytes(StandardCharsets.US_ASCII);
            byte[] frame = switch (framing) {
                case OCTET_COUNTING -> join((body.length + " ").getBytes(StandardCharsets.US_ASCII), body);
                case LF -> join(body, new byte[]{'\n'});
            };
            ScheduledFuture<?> guard = timer.schedule(this::close, writeTimeoutMillis, TimeUnit.MILLISECONDS);
            try {
                out.write(frame);
                out.flush();
            } finally {
                guard.cancel(false);
            }
            if (!open) throw new IOException("closed during the write");
        }

        private static byte[] join(byte[] a, byte[] b) {
            byte[] r = new byte[a.length + b.length];
            System.arraycopy(a, 0, r, 0, a.length);
            System.arraycopy(b, 0, r, a.length, b.length);
            return r;
        }

        @Override
        boolean open() {
            return open;
        }

        @Override
        public void close() {
            open = false;
            closeQuietly(socket);
        }
    }

    /** UDP: one message per datagram, no delivery signal. */
    static final class Datagram extends Link {
        private final DatagramSocket socket;

        private Datagram(DatagramSocket socket) {
            this.socket = socket;
        }

        static Datagram open(InetAddress address, int port) throws Refused {
            try {
                DatagramSocket s = new DatagramSocket();
                s.connect(address, port);
                return new Datagram(s);
            } catch (IOException e) {
                throw new Refused(SyslogCode.SYS_COLLECTOR_UNREACHABLE);
            }
        }

        @Override
        void write(String message) throws IOException {
            byte[] body = message.getBytes(StandardCharsets.US_ASCII);
            socket.send(new DatagramPacket(body, body.length));
        }

        @Override
        boolean open() {
            return !socket.isClosed();
        }

        @Override
        public void close() {
            socket.close();
        }
    }
}
