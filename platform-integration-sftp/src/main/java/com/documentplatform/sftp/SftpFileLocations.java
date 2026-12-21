package com.documentplatform.sftp;

import com.documentplatform.integration.IntegrationCode;
import com.documentplatform.integration.config.IntegrationConfig;
import com.documentplatform.integration.config.SftpServer;
import com.documentplatform.integration.folder.ExportFiles;
import com.documentplatform.integration.folder.FileLocations;
import com.documentplatform.integration.result.Outcome;
import com.documentplatform.integration.watch.WatchFiles;
import com.documentplatform.notifications.secret.SecretResolver;
import com.documentplatform.outbound.Installation;
import com.documentplatform.sftp.internal.SftpFiles;
import com.documentplatform.sftp.internal.SshConnector;
import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.client.fs.SftpFileSystem;

import java.io.IOException;
import java.util.Objects;

/**
 * Where a folder export's or a watched folder's folder is, with SFTP: an integration with an SFTP server
 * ({@link IntegrationConfig#sftp()}) gets one SSH connection for its pass, every other one the local files. Give it to
 * {@code FolderExport} and {@code WatchedFolder} in place of their local files.
 *
 * <p>Each connection: the host through the installation's address rules and a connection only to the address they
 * checked; the server's host key compared with the pinned fingerprints before anything is sent (never accepted on
 * first sight); only current algorithms; the password or key read from the secret store for this connection.
 * Nothing is logged here; the pass logs its outcome and code.
 */
public final class SftpFileLocations implements FileLocations {

    private final SshConnector connector;
    private final FileLocations local;

    /** SFTP servers, and local folders and shares for the integrations without one. */
    public SftpFileLocations(Installation installation, SecretResolver secrets) {
        this(installation, secrets, FileLocations.local());
    }

    /** @param local the files for integrations without an SFTP server (a test may give its mock folder) */
    public SftpFileLocations(Installation installation, SecretResolver secrets, FileLocations local) {
        this.connector = new SshConnector(Objects.requireNonNull(installation, "installation"),
                Objects.requireNonNull(secrets, "secrets"));
        this.local = Objects.requireNonNull(local, "local");
    }

    /**
     * The host key the integration's SFTP server presents, read without signing in, for the admin to compare with
     * the fingerprint the server's owner gives them. The platform never pins it by itself.
     *
     * @param fingerprint {@code SHA256:…} as {@code ssh-keygen -lf} prints it
     * @param algorithm   the key's type, for example {@code ssh-ed25519}
     * @param pinned      whether it is one of the integration's pinned fingerprints
     */
    public record PresentedKey(String fingerprint, String algorithm, boolean pinned) {
    }

    /** @throws Unavailable when the integration has no SFTP server, or the server cannot be reached */
    public PresentedKey presentedHostKey(IntegrationConfig c) throws Unavailable {
        if (c.sftp() == null) throw new Unavailable(Outcome.NOT_CONFIGURED, IntegrationCode.INT_CONFIG_SFTP_INVALID);
        SshConnector.Presented p = connector.presented(c.sftp());
        return new PresentedKey(p.fingerprint(), p.algorithm(), p.pinned());
    }

    @Override
    public Opened<ExportFiles> forExport(IntegrationConfig c) throws Unavailable {
        if (c.sftp() == null) return local.forExport(c);
        Opened<WatchFiles> o = open(c.sftp());
        return new Opened<>() {
            @Override
            public ExportFiles files() {
                return o.files();
            }

            @Override
            public void close() {
                o.close();
            }
        };
    }

    @Override
    public Opened<WatchFiles> forWatch(IntegrationConfig c) throws Unavailable {
        if (c.sftp() == null) return local.forWatch(c);
        return open(c.sftp());
    }

    private Opened<WatchFiles> open(SftpServer s) throws Unavailable {
        SshConnector.Connection conn = connector.open(s);
        SshConnector.Sftp opened;
        try {
            opened = connector.sftp(conn);
        } catch (Unavailable u) {
            conn.close();
            throw u;
        }
        SftpFileSystem fs = opened.fs();
        SftpClient sftp = opened.client();
        SftpFiles files = new SftpFiles(conn.session(), fs, sftp, s.operationTimeout());
        return new Opened<>() {
            @Override
            public WatchFiles files() {
                return files;
            }

            @Override
            public void close() {
                try {
                    sftp.close();
                } catch (IOException | RuntimeException ignored) {
                    // The session is closed next anyway.
                }
                try {
                    fs.close();
                } catch (IOException | RuntimeException ignored) {
                    // As above.
                }
                conn.close();
            }
        };
    }
}
