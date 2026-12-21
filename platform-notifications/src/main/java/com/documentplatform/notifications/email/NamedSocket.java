package com.documentplatform.notifications.email;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.SocketOption;
import java.net.SocketTimeoutException;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A connected socket that says it is connected to the mail server, by its configured name and port, whatever it is
 * really connected to: the outbound proxy's tunnel, or the address the guard checked. Angus Mail takes the server's
 * name from the socket it is given ({@code getInetAddress().getHostName()}), and checks the certificate after
 * STARTTLS against that name, so without this it would check the proxy's name, or the name a reverse lookup gives.
 * No name is looked up here.
 *
 * <p>Writes have a time limit too (Angus applies its own only to sockets it opens): a write that takes longer closes
 * the socket and ends in a {@link SocketTimeoutException}.
 */
final class NamedSocket extends Socket {

    private static final ScheduledExecutorService WRITE_GUARD = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "mail-write-timeouts");
        t.setDaemon(true);
        return t;
    });

    private final Socket inner;
    private final String name;
    private final int port;
    private final long writeTimeoutMillis;
    private final InetAddress named;
    private static final int RUNNING = 0;
    private static final int DONE = 1;
    private static final int TIMED_OUT = 2;
    private OutputStream guardedOut;

    NamedSocket(Socket inner, String name, int port, Duration writeTimeout) throws IOException {
        this.inner = inner;
        this.name = name;
        this.port = port;
        this.writeTimeoutMillis = Math.max(1, writeTimeout.toMillis());
        InetAddress real = inner.getInetAddress();
        // the configured name with the connected address: InetAddress.getByAddress never looks anything up
        this.named = InetAddress.getByAddress(name, real == null ? new byte[]{0, 0, 0, 0} : real.getAddress());
    }

    @Override
    public InetAddress getInetAddress() {
        return named;
    }

    @Override
    public int getPort() {
        return port;
    }

    @Override
    public SocketAddress getRemoteSocketAddress() {
        return InetSocketAddress.createUnresolved(name, port);
    }

    @Override
    public InputStream getInputStream() throws IOException {
        return inner.getInputStream();
    }

    @Override
    public synchronized OutputStream getOutputStream() throws IOException {
        if (guardedOut == null) guardedOut = new GuardedOutput(inner.getOutputStream());
        return guardedOut;
    }

    /** Each write and flush under the time limit. */
    private final class GuardedOutput extends FilterOutputStream {
        GuardedOutput(OutputStream o) {
            super(o);
        }

        @Override
        public void write(int b) throws IOException {
            guarded(() -> out.write(b));
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            guarded(() -> out.write(b, off, len));
        }

        @Override
        public void flush() throws IOException {
            guarded(out::flush);
        }

        @Override
        public void close() throws IOException {
            NamedSocket.this.close();
        }

        /**
         * Runs one write with its deadline. The call and its guard race for one state: the guard closes the socket
         * only when the call is still running at the deadline, so a write that finished is never counted as timed out
         * and never has its socket closed after it; a call the guard won is always a timeout, whatever it returned.
         */
        private void guarded(IoAction action) throws IOException {
            AtomicInteger state = new AtomicInteger(RUNNING);
            ScheduledFuture<?> guard = WRITE_GUARD.schedule(() -> {
                if (state.compareAndSet(RUNNING, TIMED_OUT)) timedOut();
            }, writeTimeoutMillis, TimeUnit.MILLISECONDS);
            try {
                action.run();
            } catch (IOException e) {
                if (finished(state, guard)) throw e;
                throw timedOutWrite();
            } catch (RuntimeException | Error e) {
                finished(state, guard);
                throw e;
            }
            // a write that returned as the guard closed the socket under it is a timeout too, never a success
            if (!finished(state, guard)) throw timedOutWrite();
        }

        /** Claims the call's end; false when the guard had already timed it out (and closed the socket). */
        private static boolean finished(AtomicInteger state, ScheduledFuture<?> guard) {
            boolean first = state.compareAndSet(RUNNING, DONE);
            guard.cancel(false);
            return first;
        }

        private static SocketTimeoutException timedOutWrite() {
            return new SocketTimeoutException("the mail server took too long to take the data");
        }
    }

    @FunctionalInterface
    private interface IoAction {
        void run() throws IOException;
    }

    private void timedOut() {
        try {
            inner.close();
        } catch (IOException ignored) {
            // closed anyway
        }
    }

    // Everything else is the real socket's.

    @Override
    public void connect(SocketAddress endpoint) throws IOException {
        throw new SocketException("already connected");
    }

    @Override
    public void connect(SocketAddress endpoint, int timeout) throws IOException {
        throw new SocketException("already connected");
    }

    @Override
    public void bind(SocketAddress bindpoint) throws IOException {
        throw new SocketException("already bound");
    }

    @Override
    public InetAddress getLocalAddress() {
        return inner.getLocalAddress();
    }

    @Override
    public int getLocalPort() {
        return inner.getLocalPort();
    }

    @Override
    public SocketAddress getLocalSocketAddress() {
        return inner.getLocalSocketAddress();
    }

    @Override
    public SocketChannel getChannel() {
        return null;
    }

    @Override
    public void setTcpNoDelay(boolean on) throws SocketException {
        inner.setTcpNoDelay(on);
    }

    @Override
    public boolean getTcpNoDelay() throws SocketException {
        return inner.getTcpNoDelay();
    }

    @Override
    public void setSoLinger(boolean on, int linger) throws SocketException {
        inner.setSoLinger(on, linger);
    }

    @Override
    public int getSoLinger() throws SocketException {
        return inner.getSoLinger();
    }

    @Override
    public void sendUrgentData(int data) throws IOException {
        inner.sendUrgentData(data);
    }

    @Override
    public void setOOBInline(boolean on) throws SocketException {
        inner.setOOBInline(on);
    }

    @Override
    public boolean getOOBInline() throws SocketException {
        return inner.getOOBInline();
    }

    @Override
    public synchronized void setSoTimeout(int timeout) throws SocketException {
        inner.setSoTimeout(timeout);
    }

    @Override
    public synchronized int getSoTimeout() throws SocketException {
        return inner.getSoTimeout();
    }

    @Override
    public synchronized void setSendBufferSize(int size) throws SocketException {
        inner.setSendBufferSize(size);
    }

    @Override
    public synchronized int getSendBufferSize() throws SocketException {
        return inner.getSendBufferSize();
    }

    @Override
    public synchronized void setReceiveBufferSize(int size) throws SocketException {
        inner.setReceiveBufferSize(size);
    }

    @Override
    public synchronized int getReceiveBufferSize() throws SocketException {
        return inner.getReceiveBufferSize();
    }

    @Override
    public void setKeepAlive(boolean on) throws SocketException {
        inner.setKeepAlive(on);
    }

    @Override
    public boolean getKeepAlive() throws SocketException {
        return inner.getKeepAlive();
    }

    @Override
    public void setTrafficClass(int tc) throws SocketException {
        inner.setTrafficClass(tc);
    }

    @Override
    public int getTrafficClass() throws SocketException {
        return inner.getTrafficClass();
    }

    @Override
    public void setReuseAddress(boolean on) throws SocketException {
        inner.setReuseAddress(on);
    }

    @Override
    public boolean getReuseAddress() throws SocketException {
        return inner.getReuseAddress();
    }

    @Override
    public synchronized void close() throws IOException {
        inner.close();
    }

    @Override
    public void shutdownInput() throws IOException {
        inner.shutdownInput();
    }

    @Override
    public void shutdownOutput() throws IOException {
        inner.shutdownOutput();
    }

    @Override
    public boolean isConnected() {
        return inner.isConnected();
    }

    @Override
    public boolean isBound() {
        return inner.isBound();
    }

    @Override
    public boolean isClosed() {
        return inner.isClosed();
    }

    @Override
    public boolean isInputShutdown() {
        return inner.isInputShutdown();
    }

    @Override
    public boolean isOutputShutdown() {
        return inner.isOutputShutdown();
    }

    @Override
    public void setPerformancePreferences(int connectionTime, int latency, int bandwidth) {
        inner.setPerformancePreferences(connectionTime, latency, bandwidth);
    }

    @Override
    public <T> Socket setOption(SocketOption<T> name, T value) throws IOException {
        inner.setOption(name, value);
        return this;
    }

    @Override
    public <T> T getOption(SocketOption<T> name) throws IOException {
        return inner.getOption(name);
    }

    @Override
    public Set<SocketOption<?>> supportedOptions() {
        return inner.supportedOptions();
    }

    @Override
    public String toString() {
        return "NamedSocket[mail server]";
    }
}
