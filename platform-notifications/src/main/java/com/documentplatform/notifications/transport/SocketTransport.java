package com.documentplatform.notifications.transport;

import javax.net.ssl.SSLSocketFactory;
import java.net.Socket;
import java.time.Duration;

/**
 * How the e-mail sender opens its connection to a mail server when it does not connect by itself: through the
 * installation's outbound rules (address guard, the proxy with its sign-in). platform-notifications-spring supplies
 * one over platform-outbound for the mail servers whose setting says {@code via-outbound}. Without one, the sender
 * connects directly, as before.
 *
 * <p>An implementation never puts an address or a secret in an exception text or a log.
 *
 * <p>SPI: implemented by platform-notifications-spring (or the app); called by the e-mail sender.
 */
public interface SocketTransport {

    /**
     * A plain, connected socket to {@code host:port}. The sender speaks SMTP on it, TLS included.
     *
     * @throws HttpTransport.Failed when no connection could be made: {@code REFUSED} when the outbound rules refused it
     *                              (not retried), else {@code UNREACHABLE} or {@code TIMEOUT}
     */
    Socket open(String host, int port, Duration connectTimeout) throws HttpTransport.Failed;

    /**
     * The TLS trust for these connections, for example the system's certificates plus the installation's private CA;
     * null for the Java runtime's own. Server names are always checked.
     */
    default SSLSocketFactory tls() {
        return null;
    }
}
