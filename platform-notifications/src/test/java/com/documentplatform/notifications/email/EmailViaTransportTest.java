package com.documentplatform.notifications.email;

import com.documentplatform.notifications.ChannelKind;
import com.documentplatform.notifications.FailureCode;
import com.documentplatform.notifications.Message;
import com.documentplatform.notifications.MessageKind;
import com.documentplatform.notifications.OutgoingMessage;
import com.documentplatform.notifications.SendResult;
import com.documentplatform.notifications.secret.Secret;
import com.documentplatform.notifications.secret.SecretRef;
import com.documentplatform.notifications.secret.SecretResolver;
import com.documentplatform.notifications.support.ScriptedSmtpServer;
import com.documentplatform.notifications.transport.HttpTransport;
import com.documentplatform.notifications.transport.SocketTransport;
import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.documentplatform.notifications.support.TestCatalogue.ANN;
import static com.documentplatform.notifications.support.TestCatalogue.CY;
import static com.documentplatform.notifications.support.TestCatalogue.MAIL;
import static com.documentplatform.notifications.support.TestCatalogue.TENANT;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The SMTP sender on a connection a {@link SocketTransport} opened (the outbound settings' tunnel in the app): the
 * transport is asked for the configured name and port, SMTP and the login run on its socket, and its failures become
 * the mail codes. The name {@code mail.example.invalid} never resolves, so only the transport can have connected.
 */
class EmailViaTransportTest {

    private static final String PASSWORD = "Mail-Pw-77q-SECRET";
    private static final SecretRef PASSWORD_REF = SecretRef.of("notifications/t1/mail-password");
    private static final SecretResolver SECRETS =
            ref -> ref.equals(PASSWORD_REF) ? Optional.of(Secret.of(PASSWORD)) : Optional.empty();
    private static final String NAME = "mail.example.invalid";

    private GreenMail greenMail;
    private final List<String> asked = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() {
        greenMail = new GreenMail(new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP).dynamicPort())
                .withConfiguration(GreenMailConfiguration.aConfig().withUser("notify@customer.example", "notify",
                        PASSWORD));
        greenMail.start();
    }

    @AfterEach
    void stop() {
        greenMail.stop();
    }

    private static OutgoingMessage out() {
        Message m = new Message(MessageKind.EVENT, "Approval waiting: LN 12345", List.of("Due: 2026-11-21 09:00 Z"),
                URI.create("https://app.customer.example/approvals/LN-12345"));
        return new OutgoingMessage(TENANT, MAIL, ChannelKind.EMAIL, Set.of(ANN, CY), m,
                "m-0123456789abcdef0123456789abcdef01234567");
    }

    /** Connects to the local port whatever name it is asked for, and records what it was asked. */
    private SocketTransport to(int localPort) {
        return (host, port, timeout) -> {
            asked.add(host + ":" + port);
            try {
                return new Socket(InetAddress.getLoopbackAddress(), localPort);
            } catch (IOException e) {
                throw new HttpTransport.Failed(HttpTransport.Failed.Kind.UNREACHABLE, "OUT_CANT_CONNECT");
            }
        };
    }

    private static SocketTransport failing(HttpTransport.Failed.Kind kind) {
        return (host, port, timeout) -> {
            throw new HttpTransport.Failed(kind, "OUT_TEST");
        };
    }

    private static EmailChannel channel(MailServer server, SocketTransport transport) {
        return new EmailChannel(MailServerDirectory.of(Map.of(MAIL, server)), SECRETS, null, new MicrosoftTokens(),
                s -> transport);
    }

    private static MailServer login(String host, int port, MailSecurity security) {
        return MailServer.withLogin(host, port, security, "notify", PASSWORD_REF, "notifications@customer.example")
                .withTimeouts(Duration.ofSeconds(2), Duration.ofSeconds(2));
    }

    @Test
    void theMailGoesOverTheTransportsSocketWithTheLogin() throws Exception {
        SendResult r = channel(login(NAME, 587, MailSecurity.NONE), to(greenMail.getSmtp().getPort())).send(out());
        assertTrue(r.sent(), () -> "failed: " + r.failure());
        assertEquals(2, greenMail.getReceivedMessages().length);
        assertEquals(List.of(NAME + ":587"), asked);
    }

    @Test
    void aRelayWithoutLoginToo() {
        MailServer relay = MailServer.relay(NAME, 25, MailSecurity.NONE, "notifications@customer.example")
                .withTimeouts(Duration.ofSeconds(2), Duration.ofSeconds(2));
        SendResult r = channel(relay, to(greenMail.getSmtp().getPort())).send(out());
        assertTrue(r.sent(), () -> "failed: " + r.failure());
        assertEquals(2, greenMail.getReceivedMessages().length);
    }

    @Test
    void aWrongPasswordIsStillTheLoginRefusal() {
        SecretResolver wrong = ref -> Optional.of(Secret.of("not-the-password"));
        EmailChannel c = new EmailChannel(MailServerDirectory.of(Map.of(MAIL, login(NAME, 587, MailSecurity.NONE))),
                wrong, null, new MicrosoftTokens(), s -> to(greenMail.getSmtp().getPort()));
        assertFailed(FailureCode.MAIL_LOGIN_REFUSED, false, c.send(out()));
    }

    @Test
    void theTransportsFailuresBecomeTheMailCodes() {
        MailServer server = login(NAME, 587, MailSecurity.STARTTLS);
        assertFailed(FailureCode.MAIL_OUTBOUND_REFUSED, false,
                channel(server, failing(HttpTransport.Failed.Kind.REFUSED)).send(out()));
        assertFailed(FailureCode.MAIL_SERVER_UNREACHABLE, true,
                channel(server, failing(HttpTransport.Failed.Kind.UNREACHABLE)).send(out()));
        assertFailed(FailureCode.MAIL_TIMEOUT, true,
                channel(server, failing(HttpTransport.Failed.Kind.TIMEOUT)).send(out()));
    }

    @Test
    void aServerThatNeverAnswersOnTheTunnelIsATimeout() throws Exception {
        try (ScriptedSmtpServer silent = new ScriptedSmtpServer()) {
            silent.silent = true;
            MailServer server = login(NAME, 587, MailSecurity.NONE).withTimeouts(Duration.ofSeconds(2),
                    Duration.ofMillis(500));
            assertFailed(FailureCode.MAIL_TIMEOUT, true, channel(server, to(silent.port())).send(out()));
        }
    }

    @Test
    void starttlsRequiredButNotOfferedOnTheTunnelIsTlsFailed() throws Exception {
        try (ScriptedSmtpServer plain = new ScriptedSmtpServer()) {
            assertFailed(FailureCode.MAIL_TLS_FAILED, false,
                    channel(login(NAME, 587, MailSecurity.STARTTLS), to(plain.port())).send(out()));
        }
    }

    @Test
    void implicitTlsIsWrappedBeforeSmtpAndAnUntrustedCertificateIsTlsFailed() throws Exception {
        GreenMail smtps = new GreenMail(new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTPS).dynamicPort());
        smtps.start();
        try {
            assertFailed(FailureCode.MAIL_TLS_FAILED, false,
                    channel(login(NAME, 465, MailSecurity.TLS), to(smtps.getSmtps().getPort())).send(out()));
            assertEquals(0, smtps.getReceivedMessages().length);
        } finally {
            smtps.stop();
        }
    }

    @Test
    void withoutATransportForTheServerTheSenderConnectsDirectlyAsBefore() {
        int port = greenMail.getSmtp().getPort();
        EmailChannel c = new EmailChannel(MailServerDirectory.of(Map.of(MAIL, login("127.0.0.1", port,
                MailSecurity.NONE))), SECRETS, null, new MicrosoftTokens(), s -> null);
        SendResult r = c.send(out());
        assertTrue(r.sent(), () -> "failed: " + r.failure());
        assertTrue(asked.isEmpty());
    }

    @Test
    void theNamedSocketReportsTheServersNameAndPortWithoutALookup() throws Exception {
        try (Socket plain = new Socket(InetAddress.getLoopbackAddress(), greenMail.getSmtp().getPort());
             NamedSocket named = new NamedSocket(plain, NAME, 587, Duration.ofSeconds(1))) {
            assertEquals(NAME, named.getInetAddress().getHostName());
            assertEquals(587, named.getPort());
            assertTrue(named.isConnected());
            assertThrows(IOException.class, () -> named.connect(null));
        }
    }

    @Test
    void aWriteTheServerNeverTakesTimesOutAndClosesTheSocket() throws Exception {
        try (ServerSocket listening = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             Socket plain = new Socket(InetAddress.getLoopbackAddress(), listening.getLocalPort());
             Socket peer = listening.accept();
             NamedSocket named = new NamedSocket(plain, NAME, 587, Duration.ofMillis(300))) {
            OutputStream o = named.getOutputStream();
            byte[] chunk = new byte[64 * 1024];
            long start = System.nanoTime();
            assertThrows(SocketTimeoutException.class, () -> {
                for (int k = 0; k < 100_000; k++) o.write(chunk); // the peer never reads: the buffers fill up
            });
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(10)) < 0);
            assertTrue(named.isClosed());
        }
    }

    @Test
    void finishedWritesNeverHaveTheirSocketClosedLater() throws Exception {
        try (ServerSocket listening = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             Socket plain = new Socket(InetAddress.getLoopbackAddress(), listening.getLocalPort());
             Socket peer = listening.accept();
             NamedSocket named = new NamedSocket(plain, NAME, 587, Duration.ofMillis(200))) {
            OutputStream o = named.getOutputStream();
            for (int k = 0; k < 200; k++) {
                o.write(k);
                o.flush();
            }
            Thread.sleep(500); // past every write's deadline
            assertFalse(named.isClosed());
            o.write(1);
            o.flush();
            assertEquals(201, peer.getInputStream().readNBytes(201).length);
        }
    }

    private static void assertFailed(FailureCode code, boolean retryable, SendResult r) {
        assertFalse(r.sent(), "expected " + code);
        assertEquals(code, r.failure());
        assertEquals(retryable, r.failure().retryable());
    }
}
