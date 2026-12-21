package com.documentplatform.identity.spring;

import com.documentplatform.identity.signin.DirectorySockets;
import com.documentplatform.notifications.secret.SecretResolver;
import com.documentplatform.outbound.Installation;
import com.documentplatform.outbound.Outbound;
import com.documentplatform.outbound.ProxyTunnel;
import com.documentplatform.outbound.TrustBundle;

import javax.net.ssl.SSLSocketFactory;
import java.net.Socket;
import java.time.Duration;
import java.util.Objects;

/**
 * The LDAP test sign-in's connections over platform-outbound's {@link ProxyTunnel}: the address guard first, then the
 * installation's proxy (CONNECT with its Basic sign-in) or the checked address directly; TLS trusts the system's
 * certificates plus the installation's private CA. A failure carries its outbound code only, never the address.
 */
final class OutboundDirectorySockets implements DirectorySockets {

    private static final System.Logger LOG = System.getLogger(OutboundDirectorySockets.class.getName());

    private final Installation installation;
    private final SecretResolver secrets;
    private final SSLSocketFactory tls;

    /** @param secrets reads the proxy password; may be null when the proxy has no sign-in */
    OutboundDirectorySockets(Installation installation, SecretResolver secrets) {
        this.installation = Objects.requireNonNull(installation, "installation");
        this.secrets = secrets;
        this.tls = TrustBundle.context(installation.privateCaCertificates()).getSocketFactory();
    }

    @Override
    public Socket open(String host, int port, Duration connectTimeout) throws Refused {
        try {
            return ProxyTunnel.open(installation, secrets, host, port, connectTimeout);
        } catch (Outbound.Failure f) {
            LOG.log(System.Logger.Level.INFO, "directory test connection through the outbound settings failed: code="
                    + f.code().name());
            throw new Refused(f.code().name());
        }
    }

    @Override
    public SSLSocketFactory tls() {
        return tls;
    }
}
