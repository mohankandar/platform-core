package com.documentplatform.identity.signin;

import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.net.Socket;
import java.time.Duration;
import java.util.regex.Pattern;

/**
 * How the LDAP test sign-in reaches a directory server: a connected plain socket to the configured name and port. In
 * production the installation's outbound rules (identity-spring, over platform-outbound: the address guard with the
 * checked address pinned, or the proxy). TLS is the test sign-in's own, on the configured name.
 */
public interface DirectorySockets {

    /**
     * A connected plain socket to {@code host:port}, by name (the implementation resolves and checks it).
     *
     * @throws Refused     when the installation's rules refused the connection
     * @throws IOException when the server cannot be reached
     */
    Socket open(String host, int port, Duration connectTimeout) throws IOException;

    /**
     * The TLS trust for these connections, for example the system's certificates plus the installation's private CA;
     * null for the Java runtime's own. The server's name is always checked.
     */
    default SSLSocketFactory tls() {
        return null;
    }

    /** The installation's rules refused the connection; the reason is a code such as {@code OUT_ADDRESS_BLOCKED}. */
    final class Refused extends IOException {

        private static final Pattern CODE = Pattern.compile("[A-Z0-9_]{1,64}");

        private final String reason;

        /** @param reason a code ({@code [A-Z0-9_]{1,64}}); anything else becomes {@code REFUSED} */
        public Refused(String reason) {
            super("refused", null);
            this.reason = reason != null && CODE.matcher(reason).matches() ? reason : "REFUSED";
        }

        public String reason() {
            return reason;
        }

        @Override
        public String getMessage() {
            return "refused: " + reason;
        }
    }
}
