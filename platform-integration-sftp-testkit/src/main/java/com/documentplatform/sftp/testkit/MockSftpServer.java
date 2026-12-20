package com.documentplatform.sftp.testkit;

import org.apache.sshd.common.NamedFactory;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyEncryptionContext;
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.common.kex.BuiltinDHFactories;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.common.signature.BuiltinSignatures;
import org.apache.sshd.server.ServerBuilder;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.session.ServerSession;
import org.apache.sshd.server.subsystem.SubsystemFactory;
import org.apache.sshd.sftp.common.SftpConstants;
import org.apache.sshd.sftp.common.SftpException;
import org.apache.sshd.sftp.server.FileHandle;
import org.apache.sshd.sftp.server.SftpEventListener;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PublicKey;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * An SFTP server for tests, on 127.0.0.1 and a free port, over a temporary folder (the server's {@code /}). Its host
 * key and the users' keys are made at run time; nothing is read from or written to the user's own SSH files. Only
 * made-up files go into it.
 *
 * <p>Switches, each until switched back: {@link #down()} / {@link #up()}, {@link #slow(Duration)}, {@link
 * #refuseSignIn(boolean)}, {@link #changeHostKey()}, {@link #oldAlgorithmsOnly()}, {@link #withoutSftp()}, {@link
 * #fullAfter(long)}, {@link #dropAfter(long)}, {@link #corruptReads(boolean)}. {@link #signIns()} counts sign-ins,
 * so a test sees that a refused host key stopped before one.
 */
public final class MockSftpServer implements AutoCloseable {

    static {
        // Bouncy Castle stays a private provider of the SSH code; the JVM's provider list is not changed.
        if (System.getProperty("org.apache.sshd.security.provider.BC.useNamed") == null) {
            System.setProperty("org.apache.sshd.security.provider.BC.useNamed", "false");
        }
    }

    private final Path root;
    private final Map<String, String> passwords = new ConcurrentHashMap<>();
    private final Map<String, PublicKey> keys = new ConcurrentHashMap<>();
    private final AtomicInteger signIns = new AtomicInteger();
    private final AtomicLong written = new AtomicLong();
    private volatile KeyPair hostKey;
    private volatile boolean refuseSignIn;
    private volatile boolean oldOnly;
    private volatile boolean noSftp;
    private volatile boolean corrupt;
    private volatile long fullAfter = -1;
    private volatile long dropAfter = -1;
    private volatile Duration slow = Duration.ZERO;
    private volatile int port;
    private SshServer server;

    private MockSftpServer(Path root) {
        this.root = root;
        this.hostKey = newKey();
    }

    /** A server over {@code root} (the server's {@code /}), started. */
    public static MockSftpServer start(Path root) {
        MockSftpServer s = new MockSftpServer(root);
        s.up();
        return s;
    }

    public String host() {
        return "127.0.0.1";
    }

    public int port() {
        return port;
    }

    /** The server's folder on this machine, to put files in or check what was written. */
    public Path root() {
        return root;
    }

    /** The host key's fingerprint as {@code ssh-keygen -lf} prints it ({@code SHA256:…}). */
    public String hostKeyFingerprint() {
        return KeyUtils.getFingerPrint(hostKey.getPublic());
    }

    /** A user who signs in with this password. */
    public MockSftpServer withPassword(String user, String password) {
        passwords.put(user, password);
        return this;
    }

    /**
     * A user who signs in with a new Ed25519 key.
     *
     * @param passphrase the key file's passphrase, or null for none
     * @return the private key as OpenSSH key text, as it would be kept in the secret store
     */
    public String withKey(String user, String passphrase) {
        KeyPair kp = newKey();
        keys.put(user, kp.getPublic());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            OpenSSHKeyEncryptionContext options = null;
            if (passphrase != null) {
                options = new OpenSSHKeyEncryptionContext();
                options.setCipherName("AES");
                options.setCipherMode("CTR");
                options.setCipherType("256");
                options.setPassword(passphrase);
            }
            OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(kp, "test", options, out);
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException("The test key could not be written", e);
        }
        return out.toString(StandardCharsets.US_ASCII);
    }

    /** Sign-ins that succeeded since the start. */
    public int signIns() {
        return signIns.get();
    }

    public MockSftpServer refuseSignIn(boolean on) {
        refuseSignIn = on;
        return this;
    }

    /** Each SFTP request waits this long before it is answered. */
    public MockSftpServer slow(Duration d) {
        slow = d;
        return this;
    }

    /** A new host key (the server was replaced or its key changed); restarts the server on the same port. */
    public MockSftpServer changeHostKey() {
        hostKey = newKey();
        restart();
        return this;
    }

    /** Only SHA-1 key exchange and the SHA-1 RSA signature from now on; restarts on the same port. */
    public MockSftpServer oldAlgorithmsOnly() {
        oldOnly = true;
        hostKey = rsaKey();
        restart();
        return this;
    }

    /** Signing in works, but the sftp subsystem is not offered; restarts on the same port. */
    public MockSftpServer withoutSftp() {
        noSftp = true;
        restart();
        return this;
    }

    /** Writing fails with "no space" once this many bytes were written in total. */
    public MockSftpServer fullAfter(long bytes) {
        fullAfter = bytes;
        written.set(0);
        return this;
    }

    /** The connection is dropped once this many bytes were written in total. */
    public MockSftpServer dropAfter(long bytes) {
        dropAfter = bytes;
        written.set(0);
        return this;
    }

    /** What is read back differs from what is on the disk (one byte changed). */
    public MockSftpServer corruptReads(boolean on) {
        corrupt = on;
        return this;
    }

    /** Stops accepting connections (the port is kept for {@link #up()}). */
    public MockSftpServer down() {
        try {
            if (server != null) server.stop(true);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server = null;
        return this;
    }

    /** Starts again, on the same port after the first start. */
    public MockSftpServer up() {
        SshServer sv = SshServer.setUpDefaultServer();
        sv.setHost(host());
        sv.setPort(port);
        sv.setKeyPairProvider(KeyPairProvider.wrap(hostKey));
        if (oldOnly) {
            sv.setKeyExchangeFactories(NamedFactory.setUpTransformedFactories(false,
                    List.of(BuiltinDHFactories.dhg14, BuiltinDHFactories.dhg1), ServerBuilder.DH2KEX));
            sv.setSignatureFactories(List.of(BuiltinSignatures.rsa));
        }
        sv.setPasswordAuthenticator((user, password, session) -> {
            boolean ok = !refuseSignIn && password != null && password.equals(passwords.get(user));
            if (ok) signIns.incrementAndGet();
            return ok;
        });
        sv.setPublickeyAuthenticator((user, key, session) -> {
            PublicKey k = keys.get(user);
            boolean ok = !refuseSignIn && k != null && KeyUtils.compareKeys(k, key);
            if (ok) signIns.incrementAndGet();
            return ok;
        });
        sv.setKeyboardInteractiveAuthenticator(null);
        if (!noSftp) {
            SftpSubsystemFactory sftp = new SftpSubsystemFactory();
            sftp.addSftpEventListener(new Switches());
            sv.setSubsystemFactories(List.<SubsystemFactory>of(sftp));
        } else {
            sv.setSubsystemFactories(List.of());
        }
        sv.setFileSystemFactory(new VirtualFileSystemFactory(root));
        try {
            sv.start();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        port = sv.getPort();
        server = sv;
        return this;
    }

    private void restart() {
        down();
        up();
    }

    @Override
    public void close() {
        down();
    }

    private static KeyPair newKey() {
        try {
            return KeyUtils.generateKeyPair("ssh-ed25519", 256);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("No Ed25519 for the test server", e);
        }
    }

    private static KeyPair rsaKey() {
        try {
            return KeyUtils.generateKeyPair("ssh-rsa", 2048);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("No RSA for the test server", e);
        }
    }

    /** The failure switches, on the server's SFTP events. */
    private final class Switches implements SftpEventListener {
        @Override
        public void received(ServerSession session, int type, int id) {
            Duration d = slow;
            if (!d.isZero()) {
                try {
                    Thread.sleep(d.toMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        @Override
        public void writing(ServerSession session, String remoteHandle, FileHandle localHandle, long offset,
                            byte[] data, int dataOffset, int dataLen) throws IOException {
            long total = written.addAndGet(dataLen);
            if (fullAfter >= 0 && total > fullAfter) {
                throw new SftpException(SftpConstants.SSH_FX_NO_SPACE_ON_FILESYSTEM, "full");
            }
            if (dropAfter >= 0 && total > dropAfter) {
                session.close(true);
                throw new IOException("dropped");
            }
        }

        @Override
        public void read(ServerSession session, String remoteHandle, FileHandle localHandle, long offset,
                         byte[] data, int dataOffset, int dataLen, int readLen, Throwable thrown) {
            if (corrupt && readLen > 0) data[dataOffset] ^= 0x01;
        }
    }

    /** Makes a folder under the server's root (for a test's setup). */
    public Path folder(String name) {
        try {
            return Files.createDirectories(root.resolve(name));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

}
