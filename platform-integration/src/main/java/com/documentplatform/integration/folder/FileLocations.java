package com.documentplatform.integration.folder;

import com.documentplatform.integration.IntegrationCode;
import com.documentplatform.integration.config.IntegrationConfig;
import com.documentplatform.integration.result.Outcome;
import com.documentplatform.integration.watch.WatchFiles;

import java.util.Objects;

/**
 * Where an integration's folder is: the files a folder export or a watched folder works on for one pass, opened at its
 * start and closed at its end. A local folder or share uses {@link LocalFiles}; a folder on an SFTP server (the
 * integration's {@link IntegrationConfig#sftp()}) uses one connection per pass from the {@code platform-integration-sftp}
 * module, which supplies its own {@code FileLocations}. platform-integration itself never connects to an SFTP server.
 */
public interface FileLocations {

    /**
     * The files of {@code c}'s folder for one pass.
     *
     * @throws Unavailable when the folder's place cannot be opened (the server cannot be reached, its host key or the
     *                     sign-in is refused, or this app has no SFTP module); the pass stops with its outcome and code
     */
    Opened<ExportFiles> forExport(IntegrationConfig c) throws Unavailable;

    /** The same for a watched folder, which also lists and moves. */
    Opened<WatchFiles> forWatch(IntegrationConfig c) throws Unavailable;

    /** Files open for one pass. Closing ends the pass's connection, if it has one; it never throws. */
    interface Opened<F extends ExportFiles> extends AutoCloseable {
        F files();

        @Override
        void close();
    }

    /** Why the folder's place could not be opened: the outcome and code the pass stops with. */
    final class Unavailable extends Exception implements com.documentplatform.errors.HasPlatformCode {
        private final transient Outcome outcome;
        private final transient IntegrationCode code;

        public Unavailable(Outcome outcome, IntegrationCode code) {
            super(code.name(), null, false, false);
            this.outcome = Objects.requireNonNull(outcome, "outcome");
            this.code = code;
        }

        public Outcome outcome() {
            return outcome;
        }

        public IntegrationCode code() {
            return code;
        }

        @Override
        public com.documentplatform.errors.PlatformCode platformCode() {
            return code;
        }
    }

    /** Local folders and shares only; a folder on an SFTP server is refused with {@code INT_SFTP_NOT_INSTALLED}. */
    static FileLocations local() {
        return only(LocalFiles.INSTANCE);
    }

    /**
     * The same files for every integration without an SFTP server (local folders and shares, or a test's mock folder);
     * one with an SFTP server is refused with {@code INT_SFTP_NOT_INSTALLED}. {@code forWatch} needs {@code files} to
     * be {@link WatchFiles}.
     */
    static FileLocations only(ExportFiles files) {
        Objects.requireNonNull(files, "files");
        return new FileLocations() {
            @Override
            public Opened<ExportFiles> forExport(IntegrationConfig c) throws Unavailable {
                return opened(c, files);
            }

            @Override
            public Opened<WatchFiles> forWatch(IntegrationConfig c) throws Unavailable {
                if (!(files instanceof WatchFiles w)) {
                    throw new IllegalStateException("These files cannot be used for a watched folder");
                }
                return opened(c, w);
            }

            private <F extends ExportFiles> Opened<F> opened(IntegrationConfig c, F f) throws Unavailable {
                if (c.sftp() != null) throw new Unavailable(Outcome.NOT_CONFIGURED, IntegrationCode.INT_SFTP_NOT_INSTALLED);
                return new Opened<>() {
                    @Override
                    public F files() {
                        return f;
                    }

                    @Override
                    public void close() {
                        // Local files hold no connection.
                    }
                };
            }
        };
    }
}
