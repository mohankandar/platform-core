package com.documentplatform.sftp.internal;

import com.documentplatform.integration.IntegrationCode;
import com.documentplatform.integration.config.SftpServer;
import com.documentplatform.integration.folder.FileLocations.Unavailable;
import com.documentplatform.integration.result.Outcome;
import com.documentplatform.notifications.secret.Secret;
import com.documentplatform.notifications.secret.SecretRef;
import com.documentplatform.notifications.secret.SecretResolver;
import com.documentplatform.outbound.AddressGuard;
import com.documentplatform.outbound.Installation;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.auth.password.UserAuthPasswordFactory;
import org.apache.sshd.client.auth.pubkey.UserAuthPublicKeyFactory;
import org.apache.sshd.client.config.hosts.HostConfigEntryResolver;
import org.apache.sshd.client.keyverifier.ServerKeyVerifier;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.client.session.ClientSession.ClientSessionEvent;
import org.apache.sshd.common.NamedResource;
import org.apache.sshd.common.SshConstants;
import org.apache.sshd.common.SshException;
import org.apache.sshd.common.config.keys.FilePasswordProvider;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.keyprovider.KeyIdentityProvider;
import org.apache.sshd.common.util.security.SecurityUtils;
import org.apache.sshd.core.CoreModuleProperties;
import org.apache.sshd.sftp.SftpModuleProperties;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.PublicKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Opens one SSH session to an SFTP server: the host through the address guard, a connection only to an address it
 * checked, the host key compared with the pinned fingerprints before anything else is sent, only current algorithms,
 * and password or key sign-in with the secret read for this connection. Every failure becomes the outcome and code a
 * pass stops with; no server text, path or secret goes into a message.
 */
public final class SshConnector {

    static {
        PrivateProvider.keep();
    }

    private final Installation installation;
    private final SecretResolver secrets;

    public SshConnector(Installation installation, SecretResolver secrets) {
        this.installation = installation;
        this.secrets = secrets;
    }

    /** An open, signed-in session with its own client; closing it closes both. */
    public record Connection(SshClient client, ClientSession session) implements AutoCloseable {
        @Override
        public void close() {
            try {
                session.close(false).await(Duration.ofSeconds(5));
            } catch (IOException | RuntimeException ignored) {
                // Already gone.
            }
            try {
                client.stop();
            } catch (RuntimeException ignored) {
                // Already stopped.
            }
        }
    }

    /** The SFTP file system of a connection (for its paths) and its client (for the operations). */
    public record Sftp(org.apache.sshd.sftp.client.fs.SftpFileSystem fs, org.apache.sshd.sftp.client.SftpClient client) {
    }

    /** The key a server presented, by its fingerprint, and whether it is one of the pinned ones. */
    public record Presented(String fingerprint, String algorithm, boolean pinned) {
    }

    /** Connects and signs in. */
    public Connection open(SftpServer s) throws Unavailable {
        // the address first: a refused host never touches the secret store
        AddressGuard.Checked checked = checked(s);
        Login login = login(s);
        AtomicReference<PublicKey> seen = new AtomicReference<>();
        SshClient client = client(s, pinned(s, seen), login);
        ClientSession session = null;
        try {
            session = connect(client, s, checked);
            login.addTo(session);
            try {
                session.auth().verify(s.signInTimeout());
            } catch (IOException | RuntimeException e) {
                throw handshakeOrSignIn(e, seen.get(), s);
            }
            return new Connection(client, session);
        } catch (Unavailable u) {
            close(client, session);
            throw u;
        } catch (RuntimeException e) {
            close(client, session);
            throw new Unavailable(Outcome.CANT_CONNECT, IntegrationCode.INT_CANT_CONNECT);
        }
    }

    /**
     * The SFTP file system over a signed-in connection. A refusal while still connected means the server does not
     * offer the sftp subsystem to this account; a timeout or a dropped connection is reported as such.
     */
    public Sftp sftp(Connection c) throws Unavailable {
        org.apache.sshd.sftp.client.fs.SftpFileSystem fs = null;
        try {
            fs = org.apache.sshd.sftp.client.SftpClientFactory.instance().createSftpFileSystem(c.session());
            return new Sftp(fs, fs.getClient());
        } catch (IOException | RuntimeException e) {
            if (fs != null) {
                try {
                    fs.close();
                } catch (IOException | RuntimeException ignored) {
                    // The connection is closed next.
                }
            }
            if (timedOut(e)) throw new Unavailable(Outcome.CANT_CONNECT, IntegrationCode.INT_TIMEOUT);
            if (!c.session().isOpen()) throw new Unavailable(Outcome.CANT_CONNECT, IntegrationCode.INT_CONNECTION_LOST);
            throw new Unavailable(Outcome.NOT_CONFIGURED, IntegrationCode.INT_SFTP_NO_SFTP);
        }
    }

    /**
     * The host key the server presents, without signing in: for the admin to compare with the fingerprint the
     * server's owner gives them. No password or key is read or offered.
     */
    public Presented presented(SftpServer s) throws Unavailable {
        AtomicReference<PublicKey> seen = new AtomicReference<>();
        ServerKeyVerifier record = (session, address, key) -> {
            seen.set(key);
            return s.hostKeys().contains(KeyUtils.getFingerPrint(key));
        };
        SshClient client = client(s, record, null);
        ClientSession session = null;
        try {
            session = connect(client, s, checked(s));
            session.waitFor(EnumSet.of(ClientSessionEvent.WAIT_AUTH, ClientSessionEvent.CLOSED), s.connectTimeout());
            PublicKey key = seen.get();
            if (key == null) throw handshakeOrSignIn(new SshException("no host key"), null, s);
            String fp = KeyUtils.getFingerPrint(key);
            return new Presented(fp, KeyUtils.getKeyType(key), s.hostKeys().contains(fp));
        } catch (RuntimeException e) {
            throw new Unavailable(Outcome.CANT_CONNECT, IntegrationCode.INT_CANT_CONNECT);
        } finally {
            close(client, session);
        }
    }

    private AddressGuard.Checked checked(SftpServer s) throws Unavailable {
        AddressGuard.Checked checked = new AddressGuard(installation.allowInternalAddresses()).checked(s.host(), false);
        if (checked.refused().isPresent()) {
            throw new Unavailable(Outcome.CANT_CONNECT, IntegrationCode.of(checked.refused().get()));
        }
        return checked;
    }

    private ClientSession connect(SshClient client, SftpServer s, AddressGuard.Checked checked) throws Unavailable {
        client.start();
        Unavailable last = new Unavailable(Outcome.CANT_CONNECT, IntegrationCode.INT_CANT_CONNECT);
        // Only to the addresses the guard checked: the name is never looked up again (connection pinning).
        for (InetAddress a : checked.addresses()) {
            try {
                return client.connect(s.user(), new InetSocketAddress(a, s.port())).verify(s.connectTimeout())
                        .getSession();
            } catch (IOException | RuntimeException e) {
                last = new Unavailable(Outcome.CANT_CONNECT, timedOut(e) ? IntegrationCode.INT_CONNECT_TIMEOUT
                        : IntegrationCode.INT_CANT_CONNECT);
            }
        }
        throw last;
    }

    /** Before sign-in: the host key or the algorithms; after it: the sign-in itself. */
    private static Unavailable handshakeOrSignIn(Exception e, PublicKey seen, SftpServer s) {
        if (seen != null && !s.hostKeys().contains(KeyUtils.getFingerPrint(seen))) {
            return new Unavailable(Outcome.NOT_CONFIGURED, IntegrationCode.INT_SFTP_HOST_KEY_MISMATCH);
        }
        if (seen == null && negotiationFailed(e)) {
            return new Unavailable(Outcome.NOT_CONFIGURED, IntegrationCode.INT_SFTP_NO_SHARED_ALGORITHM);
        }
        if (seen == null) {
            return new Unavailable(Outcome.CANT_CONNECT, timedOut(e) ? IntegrationCode.INT_CONNECT_TIMEOUT
                    : IntegrationCode.INT_CONNECTION_LOST);
        }
        if (timedOut(e)) return new Unavailable(Outcome.CANT_CONNECT, IntegrationCode.INT_TIMEOUT);
        return new Unavailable(Outcome.SIGN_IN_FAILED, IntegrationCode.INT_SIGN_IN_REFUSED);
    }

    private static boolean negotiationFailed(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SshException x && x.getDisconnectCode() == SshConstants.SSH2_DISCONNECT_KEY_EXCHANGE_FAILED) {
                return true;
            }
            String m = t.getMessage();
            if (m != null && m.toLowerCase(Locale.ROOT).contains("negotiate")) return true;
        }
        return false;
    }

    /** MINA SSHD's own texts and the JDK's timeout types; never the server's text. */
    static boolean timedOut(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.util.concurrent.TimeoutException || t instanceof java.net.SocketTimeoutException
                    || t instanceof java.nio.channels.InterruptedByTimeoutException) {
                return true;
            }
            if (t instanceof ConnectException || t instanceof NoRouteToHostException) return false;
            String m = t.getMessage();
            if (m != null && m.toLowerCase(Locale.ROOT).contains("timeout")) return true;
        }
        return false;
    }

    private static ServerKeyVerifier pinned(SftpServer s, AtomicReference<PublicKey> seen) {
        return (session, address, key) -> {
            seen.set(key);
            return s.hostKeys().contains(KeyUtils.getFingerPrint(key));
        };
    }

    /** A client for one connection: only our verifier, algorithms and sign-in; nothing from the user's SSH files. */
    private static SshClient client(SftpServer s, ServerKeyVerifier verifier, Login login) {
        SshClient c = Algorithms.client();
        c.setServerKeyVerifier(verifier);
        c.setHostConfigEntryResolver(HostConfigEntryResolver.EMPTY);
        c.setKeyIdentityProvider(KeyIdentityProvider.EMPTY_KEYS_PROVIDER);
        c.setPasswordIdentityProvider(org.apache.sshd.client.auth.password.PasswordIdentityProvider.EMPTY_PASSWORDS_PROVIDER);
        c.setFilePasswordProvider(FilePasswordProvider.EMPTY);
        if (login == null || login.password() != null) {
            c.setUserAuthFactories(List.of(UserAuthPasswordFactory.INSTANCE));
        } else {
            c.setUserAuthFactories(List.of(UserAuthPublicKeyFactory.INSTANCE));
        }
        CoreModuleProperties.IO_CONNECT_TIMEOUT.set(c, s.connectTimeout());
        CoreModuleProperties.AUTH_TIMEOUT.set(c, s.signInTimeout());
        CoreModuleProperties.CHANNEL_OPEN_TIMEOUT.set(c, s.operationTimeout());
        SftpModuleProperties.SFTP_CHANNEL_OPEN_TIMEOUT.set(c, s.operationTimeout());
        return c;
    }

    private static void close(SshClient client, ClientSession session) {
        if (session != null) {
            try {
                session.close(true);
            } catch (RuntimeException ignored) {
                // Already gone.
            }
        }
        try {
            client.stop();
        } catch (RuntimeException ignored) {
            // Not started, or already stopped.
        }
    }

    // ---- Sign-in material, read before connecting ----

    /** The password, or the key pairs, for one connection. Never kept after it. */
    private record Login(String password, List<KeyPair> keys) {
        void addTo(ClientSession session) {
            if (password != null) session.addPasswordIdentity(password);
            for (KeyPair k : keys) session.addPublicKeyIdentity(k);
        }
    }

    private Login login(SftpServer s) throws Unavailable {
        return switch (s.signIn()) {
            case SftpServer.Password p -> new Login(secret(p.password()), List.of());
            case SftpServer.Key k -> {
                String pem = secret(k.privateKey());
                String passphrase = k.passphrase() == null ? null : secret(k.passphrase());
                yield new Login(null, keys(pem, passphrase));
            }
        };
    }

    private String secret(SecretRef ref) throws Unavailable {
        Optional<Secret> s;
        try {
            s = secrets.resolve(ref);
        } catch (RuntimeException e) {
            throw new Unavailable(Outcome.CANT_CONNECT, IntegrationCode.INT_SECRET_UNAVAILABLE);
        }
        if (s.isEmpty()) throw new Unavailable(Outcome.NOT_CONFIGURED, IntegrationCode.INT_SECRET_NOT_FOUND);
        return s.get().reveal();
    }

    /** OpenSSH or PKCS#8 key text; anything unreadable (or a wrong passphrase) is {@code INT_SFTP_KEY_INVALID}. */
    private static List<KeyPair> keys(String pem, String passphrase) throws Unavailable {
        try {
            Iterable<KeyPair> loaded = SecurityUtils.loadKeyPairIdentities(null, NamedResource.ofName("sftp-key"),
                    new ByteArrayInputStream(pem.getBytes(StandardCharsets.UTF_8)),
                    passphrase == null ? FilePasswordProvider.EMPTY : FilePasswordProvider.of(passphrase));
            List<KeyPair> out = new ArrayList<>();
            if (loaded != null) loaded.forEach(out::add);
            if (out.isEmpty()) throw new Unavailable(Outcome.NOT_CONFIGURED, IntegrationCode.INT_SFTP_KEY_INVALID);
            return out;
        } catch (Unavailable u) {
            throw u;
        } catch (Exception e) {
            throw new Unavailable(Outcome.NOT_CONFIGURED, IntegrationCode.INT_SFTP_KEY_INVALID);
        }
    }
}
