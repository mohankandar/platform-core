package com.documentplatform.identity.signin.internal;

import com.documentplatform.identity.signin.DirectorySockets;

import javax.net.SocketFactory;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;

/**
 * The socket factory JNDI's LDAP provider is given ({@code java.naming.ldap.factory.socket}): every connection is made
 * by the test sign-in's {@link DirectorySockets} for the configured name, never by JNDI itself. JNDI asks for the
 * factory by its class name ({@link #getDefault()}) on the thread that opens the context, so the call's settings
 * travel in a thread-local set only around that opening.
 *
 * <p>Internal: may change in any release, not for apps.
 */
public final class DirectorySocketFactory extends SocketFactory {

    private static final ThreadLocal<Call> CURRENT = new ThreadLocal<>();
    private static final String[] PROTOCOLS = {"TLSv1.3", "TLSv1.2"};

    /** One test's connection settings. */
    public static final class Call {
        private final DirectorySockets sockets;
        private final SSLSocketFactory tls;
        private final boolean tlsFirst;
        private final Duration connectTimeout;
        private final Duration readTimeout;

        /** @param tlsFirst TLS from the first byte (ldaps); else a plain socket (StartTLS comes later, or none) */
        public Call(DirectorySockets sockets, boolean tlsFirst, Duration connectTimeout, Duration readTimeout) {
            this.sockets = Objects.requireNonNull(sockets, "sockets");
            SSLSocketFactory own = sockets.tls();
            this.tls = own != null ? own : (SSLSocketFactory) SSLSocketFactory.getDefault();
            this.tlsFirst = tlsFirst;
            this.connectTimeout = connectTimeout;
            this.readTimeout = readTimeout;
        }

        Socket open(String host, int port) throws IOException {
            Socket plain = sockets.open(host, port, connectTimeout);
            return tlsFirst ? handshake(plain, host, port, true) : plain;
        }

        /**
         * TLS over {@code plain} on the configured name: the name checked as LDAPS does, TLS 1.2 or 1.3, the handshake
         * bounded by the read timeout.
         */
        public SSLSocket handshake(Socket plain, String host, int port, boolean autoClose) throws IOException {
            try {
                SSLSocket s = (SSLSocket) tls.createSocket(plain, host, port, autoClose);
                SSLParameters p = s.getSSLParameters();
                p.setEndpointIdentificationAlgorithm("LDAPS");
                p.setProtocols(Arrays.stream(PROTOCOLS)
                        .filter(Arrays.asList(s.getSupportedProtocols())::contains).toArray(String[]::new));
                s.setSSLParameters(p);
                int before = plain.getSoTimeout();
                plain.setSoTimeout((int) Math.max(1, readTimeout.toMillis()));
                s.startHandshake();
                plain.setSoTimeout(before);
                return s;
            } catch (IOException | RuntimeException e) {
                try {
                    plain.close();
                } catch (IOException ignored) {
                    // the handshake's failure is the one reported
                }
                throw e;
            }
        }

        /** The factory StartTLS negotiates with: the same trust and checks as {@link #handshake}. */
        public SSLSocketFactory startTls() {
            Call call = this;
            return new SSLSocketFactory() {
                @Override
                public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
                    return call.handshake(s, host, port, autoClose);
                }

                @Override
                public String[] getDefaultCipherSuites() {
                    return tls.getDefaultCipherSuites();
                }

                @Override
                public String[] getSupportedCipherSuites() {
                    return tls.getSupportedCipherSuites();
                }

                @Override
                public Socket createSocket(String host, int port) throws IOException {
                    throw new SocketException("Only over the directory connection.");
                }

                @Override
                public Socket createSocket(String host, int port, InetAddress local, int localPort)
                        throws IOException {
                    throw new SocketException("Only over the directory connection.");
                }

                @Override
                public Socket createSocket(InetAddress host, int port) throws IOException {
                    throw new SocketException("Only over the directory connection.");
                }

                @Override
                public Socket createSocket(InetAddress address, int port, InetAddress local, int localPort)
                        throws IOException {
                    throw new SocketException("Only over the directory connection.");
                }
            };
        }
    }

    private final Call call;

    private DirectorySocketFactory(Call call) {
        this.call = call;
    }

    /** Runs {@code open} with {@code call} as the connection settings of this thread. */
    public static <T, E extends Exception> T with(Call call, Opening<T, E> open) throws E {
        Call before = CURRENT.get();
        CURRENT.set(Objects.requireNonNull(call, "call"));
        try {
            return open.run();
        } finally {
            if (before == null) CURRENT.remove();
            else CURRENT.set(before);
        }
    }

    /** What runs while the settings are set. */
    @FunctionalInterface
    public interface Opening<T, E extends Exception> {
        T run() throws E;
    }

    /** Called by JNDI. Refuses outside {@link #with}, so no connection is ever made without the test's rules. */
    public static SocketFactory getDefault() {
        Call c = CURRENT.get();
        if (c == null) throw new IllegalStateException("No directory test is opening a connection on this thread.");
        return new DirectorySocketFactory(c);
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        return call.open(host, port);
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress local, int localPort) throws IOException {
        return call.open(host, port);
    }

    @Override
    public Socket createSocket(InetAddress host, int port) throws IOException {
        throw new SocketException("Directory connections are made by name only.");
    }

    @Override
    public Socket createSocket(InetAddress address, int port, InetAddress local, int localPort) throws IOException {
        throw new SocketException("Directory connections are made by name only.");
    }
}
