package com.documentplatform.notifications.spring.internal;

import com.documentplatform.notifications.secret.SecretResolver;
import com.documentplatform.notifications.transport.HttpTransport.Failed;
import com.documentplatform.notifications.transport.SocketTransport;
import com.documentplatform.outbound.Installation;
import com.documentplatform.outbound.Outbound;
import com.documentplatform.outbound.ProxyTunnel;
import com.documentplatform.outbound.TrustBundle;

import javax.net.ssl.SSLSocketFactory;
import java.net.Socket;
import java.time.Duration;
import java.util.Objects;

/**
 * The mail servers' connections over platform-outbound's {@link ProxyTunnel}: the address guard first, then the
 * installation's proxy (CONNECT with its Basic sign-in) or the checked address directly; TLS trusts the system's
 * certificates plus the installation's private CA. Used only for the mail servers whose setting says
 * {@code via-outbound}. A refusal is logged with its outbound code only, never the address.
 *
 * <p>Internal: wired by the notifications auto-configuration; may change in any release, not for apps.
 */
public final class OutboundSocketTransport implements SocketTransport {

    private static final System.Logger LOG = System.getLogger(OutboundSocketTransport.class.getName());

    private final Installation installation;
    private final SecretResolver secrets;
    private final SSLSocketFactory tls;

    /** @param secrets reads the proxy password; may be null when the proxy has no sign-in */
    public OutboundSocketTransport(Installation installation, SecretResolver secrets) {
        this.installation = Objects.requireNonNull(installation, "installation");
        this.secrets = secrets;
        this.tls = TrustBundle.context(installation.privateCaCertificates()).getSocketFactory();
    }

    @Override
    public Socket open(String host, int port, Duration connectTimeout) throws Failed {
        try {
            return ProxyTunnel.open(installation, secrets, host, port, connectTimeout);
        } catch (Outbound.Failure f) {
            LOG.log(System.Logger.Level.WARNING, "mail server connection through the outbound settings failed: code="
                    + f.code().name());
            throw new Failed(OutboundHttpTransport.kind(f.code()), f.code().name());
        }
    }

    @Override
    public SSLSocketFactory tls() {
        return tls;
    }
}
