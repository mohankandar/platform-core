package com.documentplatform.outbound;

import com.documentplatform.notifications.secret.Secret;
import com.documentplatform.notifications.secret.SecretResolver;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A plain TCP connection to a host and port under the installation's outbound rules, for protocols other than HTTP
 * (SMTP, SFTP). The caller speaks its protocol on the socket, TLS included.
 * <ul>
 *   <li>The host is checked by the {@link AddressGuard} first: cloud metadata always refused, internal addresses only
 *       when allowed.</li>
 *   <li>Without a proxy, or for a host in the proxy's bypass list, the socket connects directly to the addresses the
 *       guard returned. The name is never looked up again.</li>
 *   <li>Otherwise the socket connects to the proxy and asks for {@code CONNECT host:port} by name, so the proxy
 *       resolves it. The proxy's Basic sign-in is sent on that request; the password is read from the secret store
 *       each time and never reaches the target.</li>
 * </ul>
 * The connect timeout covers the whole opening: the connection to the proxy or the target, and the proxy's answer.
 * The socket comes back with no read timeout set. Failures are {@link Outbound.Failure} with an {@link OutboundCode};
 * never an address, a header, the proxy's answer or a secret.
 */
public final class ProxyTunnel {

    /** The longest proxy answer read; a longer one is a refusal. */
    static final int MAX_ANSWER_BYTES = 8 * 1024;
    /** A host name, or an IP address (IPv6 with or without brackets): nothing that could break the CONNECT line. */
    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9.-]{1,253}|\\[?[0-9A-Fa-f:.]{2,45}]?");
    private static final Pattern STATUS = Pattern.compile("HTTP/1\\.[01] (\\d{3})(?: .*)?");

    private ProxyTunnel() {
    }

    /**
     * Opens a connection to {@code host:port} under the installation's rules, with the guard for its internal-address
     * setting.
     *
     * @param secrets reads the proxy password; required when the installation's proxy has sign-in
     * @throws Outbound.Failure {@code OUT_ADDRESS_BLOCKED}, {@code OUT_HOST_UNKNOWN}, {@code OUT_CANT_CONNECT},
     *                          {@code OUT_CONNECT_TIMEOUT}, {@code OUT_PROXY_REFUSED},
     *                          {@code OUT_PROXY_SIGN_IN_REFUSED}, {@code OUT_SECRET_NOT_FOUND},
     *                          {@code OUT_SECRET_UNAVAILABLE}
     */
    public static Socket open(Installation installation, SecretResolver secrets, String host, int port,
                              Duration connectTimeout) throws Outbound.Failure {
        return open(installation, new AddressGuard(installation.allowInternalAddresses()), secrets, host, port,
                connectTimeout);
    }

    /**
     * As {@link #open(Installation, SecretResolver, String, int, Duration)} with another guard, for example
     * {@code AddressGuard.forInstallation} with hosts IT names one by one.
     */
    public static Socket open(Installation installation, AddressGuard guard, SecretResolver secrets, String host,
                              int port, Duration connectTimeout) throws Outbound.Failure {
        Objects.requireNonNull(installation, "installation");
        Objects.requireNonNull(guard, "guard");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Port must be 1 to 65535");
        if (connectTimeout == null || connectTimeout.isNegative() || connectTimeout.isZero()) {
            throw new IllegalArgumentException("The connect timeout must be above zero");
        }
        ProxySettings proxy = installation.proxy();
        if (proxy != null && proxy.signIn() && secrets == null) {
            throw new IllegalArgumentException("The proxy has sign-in: a SecretResolver is needed to read its password");
        }
        if (host == null || !HOST.matcher(host).matches()) throw new Outbound.Failure(OutboundCode.OUT_HOST_UNKNOWN);
        String target = AddressGuard.normalise(host);
        boolean proxied = proxy != null && !proxy.bypasses(target);
        AddressGuard.Checked checked = guard.checked(target, proxied);
        if (checked.refused().isPresent()) throw new Outbound.Failure(checked.refused().get());
        long deadline = System.nanoTime() + connectTimeout.toNanos();
        if (!proxied) return direct(checked.addresses(), port, deadline);
        String password = proxy.signIn() ? password(proxy, secrets) : null;
        return tunnel(proxy, password, target, port, deadline);
    }

    private static Socket direct(List<InetAddress> addresses, int port, long deadline) throws Outbound.Failure {
        OutboundCode last = OutboundCode.OUT_CANT_CONNECT;
        for (InetAddress a : addresses) {
            int left = millisLeft(deadline);
            if (left <= 0) throw new Outbound.Failure(OutboundCode.OUT_CONNECT_TIMEOUT);
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(a, port), left);
                return s;
            } catch (SocketTimeoutException e) {
                close(s);
                last = OutboundCode.OUT_CONNECT_TIMEOUT;
            } catch (IOException e) {
                close(s);
                last = OutboundCode.OUT_CANT_CONNECT;
            }
        }
        throw new Outbound.Failure(last);
    }

    private static Socket tunnel(ProxySettings proxy, String password, String target, int port, long deadline)
            throws Outbound.Failure {
        Socket s = new Socket();
        try {
            // The installation's own proxy is the one name looked up here, as Outbound does.
            s.connect(new InetSocketAddress(proxy.host(), proxy.port()), Math.max(1, millisLeft(deadline)));
        } catch (SocketTimeoutException e) {
            close(s);
            throw new Outbound.Failure(OutboundCode.OUT_CONNECT_TIMEOUT);
        } catch (IOException e) {
            close(s);
            throw new Outbound.Failure(OutboundCode.OUT_CANT_CONNECT);
        }
        try {
            String authority = (target.contains(":") ? "[" + target + "]" : target) + ":" + port;
            StringBuilder request = new StringBuilder("CONNECT ").append(authority).append(" HTTP/1.1\r\n")
                    .append("Host: ").append(authority).append("\r\n");
            if (password != null) {
                request.append("Proxy-Authorization: Basic ").append(Base64.getEncoder().encodeToString(
                        (proxy.user() + ":" + password).getBytes(StandardCharsets.UTF_8))).append("\r\n");
            }
            request.append("\r\n");
            OutputStream out = s.getOutputStream();
            out.write(request.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            int status = status(s, deadline);
            if (status == 407) throw new Outbound.Failure(OutboundCode.OUT_PROXY_SIGN_IN_REFUSED);
            if (status / 100 != 2) throw new Outbound.Failure(OutboundCode.OUT_PROXY_REFUSED);
            s.setSoTimeout(0);
            return s;
        } catch (Outbound.Failure f) {
            close(s);
            throw f;
        } catch (SocketTimeoutException e) {
            close(s);
            throw new Outbound.Failure(OutboundCode.OUT_CONNECT_TIMEOUT);
        } catch (IOException e) {
            close(s);
            throw new Outbound.Failure(OutboundCode.OUT_PROXY_REFUSED);
        }
    }

    /**
     * Reads the proxy's answer head byte by byte, so nothing after it (the target's first bytes) is taken from the
     * tunnel. Returns the status; a head that is too long, unreadable or cut off is a refusal.
     */
    private static int status(Socket s, long deadline) throws IOException, Outbound.Failure {
        InputStream in = s.getInputStream();
        byte[] head = new byte[MAX_ANSWER_BYTES];
        int n = 0;
        while (n < 4 || head[n - 4] != '\r' || head[n - 3] != '\n' || head[n - 2] != '\r' || head[n - 1] != '\n') {
            if (n == head.length) throw new Outbound.Failure(OutboundCode.OUT_PROXY_REFUSED);
            int left = millisLeft(deadline);
            if (left <= 0) throw new SocketTimeoutException();
            s.setSoTimeout(left);
            int b = in.read();
            if (b < 0) throw new Outbound.Failure(OutboundCode.OUT_PROXY_REFUSED);
            head[n++] = (byte) b;
        }
        String text = new String(head, 0, n, StandardCharsets.ISO_8859_1);
        String first = text.substring(0, text.indexOf("\r\n"));
        var m = STATUS.matcher(first);
        if (!m.matches()) throw new Outbound.Failure(OutboundCode.OUT_PROXY_REFUSED);
        return Integer.parseInt(m.group(1));
    }

    private static String password(ProxySettings proxy, SecretResolver secrets) throws Outbound.Failure {
        Optional<Secret> password;
        try {
            password = secrets.resolve(proxy.password());
        } catch (RuntimeException unavailable) {
            throw new Outbound.Failure(OutboundCode.OUT_SECRET_UNAVAILABLE);
        }
        if (password.isEmpty()) throw new Outbound.Failure(OutboundCode.OUT_SECRET_NOT_FOUND);
        return password.get().reveal();
    }

    private static int millisLeft(long deadline) {
        long left = (deadline - System.nanoTime()) / 1_000_000;
        return (int) Math.max(0, Math.min(Integer.MAX_VALUE, left));
    }

    private static void close(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
            // closing anyway
        }
    }
}
