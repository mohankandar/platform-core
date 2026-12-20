package com.documentplatform.sftp.internal;

import com.documentplatform.integration.IntegrationCode;
import com.documentplatform.integration.config.SftpServer;
import com.documentplatform.integration.folder.FileLocations;
import com.documentplatform.integration.folder.LinkRefusedException;
import com.documentplatform.integration.result.Outcome;
import com.documentplatform.integration.watch.WatchFiles;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.client.extensions.openssh.OpenSSHFsyncExtension;
import org.apache.sshd.sftp.client.extensions.openssh.OpenSSHStatExtensionInfo;
import org.apache.sshd.sftp.client.extensions.openssh.OpenSSHStatPathExtension;
import org.apache.sshd.sftp.client.fs.SftpFileSystem;
import org.apache.sshd.sftp.common.SftpConstants;
import org.apache.sshd.sftp.common.SftpException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The folder operations of a folder export and a watched folder on an SFTP server, over one session for one pass.
 * The same rules as local folders: files are created new (never over an existing one) and written through
 * ({@code fsync@openssh.com} when the server offers it), renames never replace, links are never followed, read through
 * or deleted through. Each operation has the server's operation timeout: one that takes longer closes the session,
 * and the pass reports {@code INT_TIMEOUT}. Messages are our own, never the server's text or a path.
 */
public final class SftpFiles implements WatchFiles {

    static {
        PrivateProvider.keep();
    }

    private static final int CHUNK = 32 * 1024;
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "platform-sftp-timeouts");
        t.setDaemon(true);
        return t;
    });

    private final ClientSession session;
    private final SftpFileSystem fs;
    private final SftpClient sftp;
    private final Duration timeout;
    private volatile boolean timedOut;
    private static final int RUNNING = 0;
    private static final int DONE = 1;
    private static final int TIMED_OUT = 2;

    public SftpFiles(ClientSession session, SftpFileSystem fs, SftpClient sftp, Duration operationTimeout) {
        this.session = session;
        this.fs = fs;
        this.sftp = sftp;
        this.timeout = operationTimeout;
    }

    // ---- Operations with a deadline and our own error types ----

    @FunctionalInterface
    private interface Call<T> {
        T run() throws IOException;
    }

    /**
     * One operation with its deadline. The call and its alarm race for one state: the alarm closes the session only
     * when the call is still running at the deadline, so a call that finished is never counted as timed out and never
     * has its session closed after it; a call the alarm won is a timeout, whatever it returned.
     */
    private <T> T op(Call<T> call) throws IOException {
        AtomicInteger state = new AtomicInteger(RUNNING);
        ScheduledFuture<?> alarm = WATCHDOG.schedule(() -> {
            if (state.compareAndSet(RUNNING, TIMED_OUT)) {
                timedOut = true;
                session.close(true);
            }
        }, timeout.toMillis(), TimeUnit.MILLISECONDS);
        T result;
        try {
            result = call.run();
        } catch (SftpException e) {
            if (!finished(state, alarm)) throw timedOutOp();
            throw mapped(e.getStatus());
        } catch (IOException e) {
            if (!finished(state, alarm)) throw timedOutOp();
            throw new IOException("the SFTP connection failed", null);
        } catch (RuntimeException e) {
            if (!finished(state, alarm)) throw timedOutOp();
            throw new IOException("the SFTP operation failed", null);
        } catch (Error e) {
            finished(state, alarm);
            throw e;
        }
        if (!finished(state, alarm)) throw timedOutOp();
        return result;
    }

    /** Claims the call's end; false when the alarm had already timed it out (and closed the session). */
    private static boolean finished(AtomicInteger state, ScheduledFuture<?> alarm) {
        boolean first = state.compareAndSet(RUNNING, DONE);
        alarm.cancel(false);
        return first;
    }

    private static IOException timedOutOp() {
        return new IOException("the SFTP operation took longer than its timeout", null);
    }

    private static IOException mapped(int status) {
        return switch (status) {
            case SftpConstants.SSH_FX_NO_SUCH_FILE, SftpConstants.SSH_FX_NO_SUCH_PATH -> new NoSuchFileException("sftp");
            case SftpConstants.SSH_FX_PERMISSION_DENIED, SftpConstants.SSH_FX_WRITE_PROTECT ->
                    new AccessDeniedException("sftp");
            case SftpConstants.SSH_FX_FILE_ALREADY_EXISTS -> new FileAlreadyExistsException("sftp");
            case SftpConstants.SSH_FX_DIR_NOT_EMPTY -> new DirectoryNotEmptyException("sftp");
            case SftpConstants.SSH_FX_NO_SPACE_ON_FILESYSTEM, SftpConstants.SSH_FX_QUOTA_EXCEEDED ->
                    new IOException("no space left on the SFTP server", null);
            default -> new IOException("the SFTP server refused the operation", null);
        };
    }

    @Override
    public FileLocations.Unavailable placeFailure(IOException e) {
        if (timedOut) return new FileLocations.Unavailable(Outcome.CANT_CONNECT, IntegrationCode.INT_TIMEOUT);
        if (!session.isOpen()) {
            return new FileLocations.Unavailable(Outcome.CANT_CONNECT, IntegrationCode.INT_CONNECTION_LOST);
        }
        return null;
    }

    private static String at(Path p) {
        return p.toString();
    }

    // ---- ExportFiles ----

    @Override
    public Path resolve(String folder) throws IOException {
        if (!SftpServer.validPath(folder)) throw new NoSuchFileException("not an absolute path on the SFTP server");
        return fs.getPath(folder);
    }

    @Override
    public boolean reachable(Path target) {
        return session.isOpen() && !timedOut;
    }

    @Override
    public boolean isDirectory(Path p) {
        try {
            // lstat: a link is never a folder here, as everywhere else
            return op(() -> sftp.lstat(at(p))).isDirectory();
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public boolean exists(Path p) {
        try {
            op(() -> sftp.lstat(at(p)));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public void createDirectory(Path p) throws IOException {
        op(() -> {
            sftp.mkdir(at(p));
            return null;
        });
    }

    @Override
    public OutputStream create(Path p) throws IOException {
        SftpClient.CloseableHandle h = op(() -> sftp.open(at(p), SftpClient.OpenMode.Create,
                SftpClient.OpenMode.Exclusive, SftpClient.OpenMode.Write));
        return new OutputStream() {
            long offset;
            boolean closed;

            @Override
            public void write(int b) throws IOException {
                write(new byte[] {(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                for (int done = 0; done < len; ) {
                    int n = Math.min(CHUNK, len - done);
                    int from = off + done;
                    long at = offset;
                    op(() -> {
                        sftp.write(h, at, b, from, n);
                        return null;
                    });
                    offset += n;
                    done += n;
                }
            }

            /** Written through to the server's disk when it can say so, then closed. */
            @Override
            public void close() throws IOException {
                if (closed) return;
                closed = true;
                op(() -> {
                    OpenSSHFsyncExtension fsync = sftp.getExtension(OpenSSHFsyncExtension.class);
                    if (fsync != null && fsync.isSupported()) fsync.fsync(h);
                    h.close();
                    return null;
                });
            }
        };
    }

    @Override
    public InputStream open(Path p) throws IOException {
        SftpClient.CloseableHandle h = op(() -> sftp.open(at(p), SftpClient.OpenMode.Read));
        return new InputStream() {
            long offset;
            boolean closed;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                int n = read(one, 0, 1);
                return n < 0 ? -1 : one[0] & 0xff;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (len == 0) return 0;
                long at = offset;
                int n = op(() -> sftp.read(h, at, b, off, Math.min(len, CHUNK)));
                if (n > 0) offset += n;
                return n;
            }

            @Override
            public void close() throws IOException {
                if (closed) return;
                closed = true;
                op(() -> {
                    h.close();
                    return null;
                });
            }
        };
    }

    /** Renames within the server; never replaces (plain SFTP rename, never the replacing OpenSSH extension). */
    @Override
    public void rename(Path from, Path to) throws IOException {
        refuseLink(from);
        if (exists(to)) throw new FileAlreadyExistsException("sftp");
        op(() -> {
            sftp.rename(at(from), at(to));
            return null;
        });
    }

    @Override
    public void move(Path from, Path to) throws IOException {
        rename(from, to);
    }

    /**
     * Deletes a file, or a folder with everything in it, never following a link: a link at {@code p} or anywhere in
     * it is refused before anything is deleted.
     */
    @Override
    public void delete(Path p) throws IOException {
        SftpClient.Attributes a;
        try {
            a = op(() -> sftp.lstat(at(p)));
        } catch (NoSuchFileException gone) {
            return;
        }
        if (link(a)) throw new LinkRefusedException(name(p));
        if (!a.isDirectory()) {
            op(() -> {
                sftp.remove(at(p));
                return null;
            });
            return;
        }
        List<Path> files = new ArrayList<>();
        List<Path> folders = new ArrayList<>();
        walk(p, files, folders); // the whole tree first: a link anywhere refuses before anything is deleted
        for (Path f : files) {
            op(() -> {
                sftp.remove(at(f));
                return null;
            });
        }
        for (int i = folders.size() - 1; i >= 0; i--) {
            Path d = folders.get(i);
            op(() -> {
                sftp.rmdir(at(d));
                return null;
            });
        }
    }

    private void walk(Path dir, List<Path> files, List<Path> folders) throws IOException {
        folders.add(dir);
        for (SftpClient.DirEntry e : entries(dir)) {
            Path child = dir.resolve(e.getFilename());
            if (link(e.getAttributes())) throw new LinkRefusedException(e.getFilename());
            if (e.getAttributes().isDirectory()) walk(child, files, folders);
            else files.add(child);
        }
    }

    private List<SftpClient.DirEntry> entries(Path dir) throws IOException {
        return op(() -> {
            List<SftpClient.DirEntry> out = new ArrayList<>();
            for (SftpClient.DirEntry e : sftp.readDir(at(dir))) {
                if (e.getFilename().equals(".") || e.getFilename().equals("..")) continue;
                out.add(e);
            }
            return out;
        });
    }

    @Override
    public boolean link(Path p) {
        try {
            return link(op(() -> sftp.lstat(at(p))));
        } catch (NoSuchFileException gone) {
            return false;
        } catch (IOException e) {
            // Not knowable: treated as a link, so nothing is followed; a lost connection fails the next operation.
            return session.isOpen() && !timedOut;
        }
    }

    private void refuseLink(Path p) throws LinkRefusedException {
        if (link(p)) throw new LinkRefusedException(name(p));
    }

    private static boolean link(SftpClient.Attributes a) {
        return a.isSymbolicLink() || a.isOther() || !(a.isDirectory() || a.isRegularFile());
    }

    private static String name(Path p) {
        Path n = p.getFileName();
        return n == null ? "" : n.toString();
    }

    /** {@code statvfs@openssh.com} when the server offers it; otherwise unknown (the write itself then tells). */
    @Override
    public long usableSpace(Path p) throws IOException {
        OpenSSHStatPathExtension ext = sftp.getExtension(OpenSSHStatPathExtension.class);
        if (ext == null || !ext.isSupported()) throw new IOException("free space unknown", null);
        OpenSSHStatExtensionInfo info = op(() -> ext.stat(at(p)));
        return info.f_bavail * info.f_frsize;
    }

    // ---- WatchFiles ----

    @Override
    public List<Entry> list(Path folder) throws IOException {
        List<Entry> out = new ArrayList<>();
        for (SftpClient.DirEntry e : entries(folder)) {
            SftpClient.Attributes a = e.getAttributes();
            boolean link = link(a);
            FileTime t = a.getModifyTime();
            out.add(new Entry(e.getFilename(), a.isDirectory() && !link, link, a.getSize(),
                    t == null ? Instant.EPOCH : t.toInstant()));
        }
        return out;
    }

    @Override
    public Path realPath(Path p) throws IOException {
        return fs.getPath(op(() -> sftp.canonicalPath(at(p))));
    }
}
