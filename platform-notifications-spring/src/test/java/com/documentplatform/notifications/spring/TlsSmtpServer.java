package com.documentplatform.notifications.spring;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A small SMTP server on 127.0.0.1 with a test certificate: STARTTLS (offered before it, required for the login), or
 * TLS from the first byte. Records each login and each message's TLS state, never a message's text.
 */
final class TlsSmtpServer implements AutoCloseable {

    final List<String> logins = new CopyOnWriteArrayList<>();
    /** Per login, in order: whether it came over TLS (a client that logs in before STARTTLS shows false). */
    final List<Boolean> loginsOverTls = new CopyOnWriteArrayList<>();
    final List<Boolean> messagesOverTls = new CopyOnWriteArrayList<>();
    private final ServerSocket server;
    private final SSLContext tls;
    private final boolean implicit;

    private TlsSmtpServer(SSLContext tls, boolean implicit) throws IOException {
        this.tls = tls;
        this.implicit = implicit;
        this.server = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(this::accept);
    }

    static TlsSmtpServer startTls(SSLContext tls) throws IOException {
        return new TlsSmtpServer(tls, false);
    }

    static TlsSmtpServer implicitTls(SSLContext tls) throws IOException {
        return new TlsSmtpServer(tls, true);
    }

    int port() {
        return server.getLocalPort();
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket c = server.accept();
                Thread.ofVirtual().start(() -> serve(c));
            } catch (IOException e) {
                return;
            }
        }
    }

    private Socket serverTls(Socket plain) throws IOException {
        SSLSocket s = (SSLSocket) tls.getSocketFactory().createSocket(plain, null, true);
        s.setUseClientMode(false);
        s.startHandshake();
        return s;
    }

    private void serve(Socket client) {
        Socket s = client;
        try {
            s.setSoTimeout(5_000);
            boolean secure = false;
            if (implicit) {
                s = serverTls(s);
                secure = true;
            }
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            reply(out, "220 test ESMTP");
            while (true) {
                String line = line(in);
                if (line == null) return;
                String cmd = line.toUpperCase();
                if (cmd.startsWith("EHLO") || cmd.startsWith("HELO")) {
                    reply(out, secure || implicit ? "250-test\r\n250 AUTH LOGIN PLAIN XOAUTH2"
                            : "250-test\r\n250 STARTTLS");
                } else if (cmd.startsWith("STARTTLS")) {
                    reply(out, "220 go ahead");
                    s = serverTls(s);
                    in = s.getInputStream();
                    out = s.getOutputStream();
                    secure = true;
                } else if (cmd.startsWith("AUTH LOGIN")) {
                    reply(out, "334 VXNlcm5hbWU6");
                    String user = decode(line(in));
                    reply(out, "334 UGFzc3dvcmQ6");
                    logins.add(user + ":" + decode(line(in)));
                    loginsOverTls.add(secure);
                    reply(out, "235 2.7.0 ok");
                } else if (cmd.startsWith("AUTH XOAUTH2")) {
                    String rest = line.length() > 12 ? line.substring(13).trim() : "";
                    if (rest.isEmpty()) {
                        reply(out, "334 ");
                        rest = line(in);
                    }
                    // "user=<mailbox>\u0001auth=Bearer <token>\u0001\u0001"
                    String user = "";
                    String bearer = "";
                    for (String part : decode(rest).split("\u0001")) {
                        if (part.startsWith("user=")) user = part.substring(5);
                        if (part.startsWith("auth=Bearer ")) bearer = part.substring(12);
                    }
                    logins.add("xoauth2 " + user + ":" + bearer);
                    loginsOverTls.add(secure);
                    reply(out, "235 2.7.0 ok");
                } else if (cmd.startsWith("AUTH PLAIN")) {
                    String rest = line.length() > 10 ? line.substring(11).trim() : "";
                    if (rest.isEmpty()) {
                        reply(out, "334 ");
                        rest = line(in);
                    }
                    String[] parts = decode(rest).split("\u0000");
                    logins.add(parts[1] + ":" + parts[2]);
                    loginsOverTls.add(secure);
                    reply(out, "235 2.7.0 ok");
                } else if (cmd.startsWith("MAIL") || cmd.startsWith("RCPT") || cmd.startsWith("RSET")
                        || cmd.startsWith("NOOP")) {
                    reply(out, "250 ok");
                } else if (cmd.startsWith("DATA")) {
                    reply(out, "354 go on");
                    String l;
                    do {
                        l = line(in);
                    } while (l != null && !l.equals("."));
                    messagesOverTls.add(secure);
                    reply(out, "250 queued");
                } else if (cmd.startsWith("QUIT")) {
                    reply(out, "221 bye");
                    return;
                } else {
                    reply(out, "502 not here");
                }
            }
        } catch (IOException e) {
            // the client went, or its TLS failed
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
                // closing anyway
            }
        }
    }

    private static String decode(String b64) {
        return b64 == null ? "" : new String(Base64.getDecoder().decode(b64.trim()), StandardCharsets.UTF_8);
    }

    private static void reply(OutputStream out, String text) throws IOException {
        out.write((text + "\r\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    /** One line, read byte by byte so nothing after it is taken before STARTTLS. */
    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') return b.toString(StandardCharsets.UTF_8).replace("\r", "");
            b.write(c);
        }
        return b.size() == 0 ? null : b.toString(StandardCharsets.UTF_8);
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
