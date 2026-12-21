package com.documentplatform.notifications.spring;

import com.documentplatform.integration.testkit.MockProxy;
import com.documentplatform.integration.testkit.TestCertificates;
import com.documentplatform.notifications.Channel;
import com.documentplatform.notifications.ChannelKind;
import com.documentplatform.notifications.EventCatalogue;
import com.documentplatform.notifications.EventKind;
import com.documentplatform.notifications.EventType;
import com.documentplatform.notifications.FailureCode;
import com.documentplatform.notifications.Message;
import com.documentplatform.notifications.MessageKind;
import com.documentplatform.notifications.OutgoingMessage;
import com.documentplatform.notifications.RecipientResolver;
import com.documentplatform.notifications.Schedule;
import com.documentplatform.notifications.SendResult;
import com.documentplatform.notifications.secret.Secret;
import com.documentplatform.notifications.secret.SecretRef;
import com.documentplatform.notifications.secret.SecretResolver;
import com.documentplatform.notifications.transport.SocketTransport;
import com.documentplatform.outbound.spring.OutboundAutoConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import javax.sql.DataSource;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * With {@code via-outbound} on, the SMTP connection goes through platform-outbound's tunnel: the address guard, the
 * proxy with its sign-in, the private CA; STARTTLS and TLS from the start checked on the configured name; port 25 only
 * when its setting allows it, never on the hosted service. Against a local SMTP server whose certificate a private CA
 * signed.
 */
class SmtpViaOutboundTest {

    static final String N = "platform.notifications.";
    static final SecretRef MAIL_PASSWORD = SecretRef.of("notifications/mail-password");
    static final SecretRef PROXY_PASSWORD = SecretRef.of("notifications/proxy-password");

    @TempDir
    Path dir;

    private SSLContext serverTls;
    private Path caFile;
    private TlsSmtpServer startTls;
    private TlsSmtpServer implicitTls;
    private boolean intercepted;
    private final Map<SecretRef, String> secrets = new ConcurrentHashMap<>();
    private final Db db = Db.migrated();

    @BeforeEach
    void start() throws Exception {
        TestCertificates.Ca ca = TestCertificates.ca(dir, "mail-ca");
        TestCertificates.Server cert = TestCertificates.server(dir, ca, "mail", "dns:localhost");
        caFile = Files.writeString(dir.resolve("mail-ca.pem"), ca.pem());
        serverTls = cert.context();
        startTls = TlsSmtpServer.startTls(serverTls);
        implicitTls = TlsSmtpServer.implicitTls(serverTls);
        secrets.put(MAIL_PASSWORD, "Mail-Pw-SECRET-1");
        secrets.put(PROXY_PASSWORD, "Proxy-Pw-SECRET-2");
        intercepted = !cert.certificate().equals(peerCertificate(implicitTls.port()));
    }

    @AfterEach
    void stop() throws Exception {
        startTls.close();
        implicitTls.close();
    }

    /** Something on this machine re-signing TLS to 127.0.0.1: the checks that need the private CA's own are skipped. */
    private void needsUnchangedTls() {
        org.junit.jupiter.api.Assumptions.assumeFalse(intercepted, "TLS to 127.0.0.1 is intercepted on this machine");
    }

    private static X509Certificate peerCertificate(int port) throws Exception {
        AtomicReference<X509Certificate> seen = new AtomicReference<>();
        SSLContext any = SSLContext.getInstance("TLS");
        any.init(null, new TrustManager[]{new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] c, String a) {
            }

            public void checkServerTrusted(X509Certificate[] c, String a) {
                seen.set(c[0]);
            }

            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }}, null);
        try (SSLSocket s = (SSLSocket) any.getSocketFactory().createSocket("127.0.0.1", port)) {
            s.startHandshake();
        }
        return seen.get();
    }

    @Configuration(proxyBeanMethods = false)
    class AppBeans {
        @Bean
        EventCatalogue catalogue() {
            return EventCatalogue.builder(TestApp.IT_ADMIN).register(EventType.builder("service.store-down",
                    "Store down", EventKind.TECHNICAL).schedule(Schedule.immediately()).recipients(TestApp.IT_ADMIN)
                    .build()).build();
        }

        @Bean
        RecipientResolver recipients() {
            return (tenant, entity, role) -> Set.of(TestApp.ADMIN);
        }

        @Bean
        SecretResolver secrets() {
            return ref -> Optional.ofNullable(secrets.get(ref)).map(Secret::of);
        }
    }

    private ApplicationContextRunner app(String host, int port, String security, String... more) {
        List<String> p = new ArrayList<>(List.of(N + "mail.host=" + host, N + "mail.port=" + port,
                N + "mail.security=" + security, N + "mail.username=notify",
                N + "mail.password-secret=" + MAIL_PASSWORD.value(),
                N + "mail.from-address=notifications@customer.example", N + "mail.connect-timeout=3s",
                N + "mail.read-timeout=3s"));
        p.addAll(List.of(more));
        DataSource ds = db.owner;
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OutboundAutoConfiguration.class,
                        NotificationsAutoConfiguration.class))
                .withBean(AppBeans.class, () -> new AppBeans())
                .withBean(DataSource.class, () -> ds)
                .withPropertyValues(p.toArray(String[]::new));
    }

    private String[] outbound(String... more) {
        List<String> p = new ArrayList<>(List.of("platform.outbound.installation=ON_PREMISES",
                "platform.outbound.allow-internal-addresses=true", "platform.outbound.private-ca-file=" + caFile,
                N + "mail.via-outbound=true"));
        p.addAll(List.of(more));
        return p.toArray(String[]::new);
    }

    private static String[] proxy(MockProxy proxy) {
        return new String[]{"platform.outbound.proxy.host=" + proxy.host(), "platform.outbound.proxy.port="
                + proxy.port()};
    }

    private static SendResult send(ApplicationContext ctx) {
        Channel mail = ctx.getBean(NotificationChannels.class).channels().stream()
                .filter(c -> c.kind() == ChannelKind.EMAIL).findFirst().orElseThrow();
        return mail.send(new OutgoingMessage(TestApp.TENANT, TestApp.MAIL, ChannelKind.EMAIL, Set.of(TestApp.ADMIN),
                new Message(MessageKind.EVENT, "Store down", List.of("Since 10:00"),
                        URI.create("https://app.customer.example/status")),
                "m-0123456789abcdef0123456789abcdef01234567"));
    }

    private static String[] join(String[] a, String... b) {
        List<String> all = new ArrayList<>(List.of(a));
        all.addAll(List.of(b));
        return all.toArray(String[]::new);
    }

    @Test
    void starttlsThroughTheProxyDeliversWithTheLoginAndTheNameChecked() {
        needsUnchangedTls();
        try (MockProxy proxy = MockProxy.start()) {
            app("localhost", startTls.port(), "STARTTLS", join(outbound(), proxy(proxy))).run(ctx -> {
                assertNull(ctx.getStartupFailure());
                assertNotNull(ctx.getBean(SocketTransport.class));
                SendResult r = send(ctx);
                assertTrue(r.sent(), () -> "failed: " + r.failure());
                assertEquals(List.of("localhost:" + startTls.port()), proxy.targets());
                assertEquals(List.of("notify:Mail-Pw-SECRET-1"), startTls.logins);
                assertEquals(List.of(true), startTls.loginsOverTls, "the login only after STARTTLS");
                assertEquals(List.of(true), startTls.messagesOverTls);
            });
        }
    }

    @Test
    void tlsFromTheStartThroughTheProxyToo() {
        needsUnchangedTls();
        try (MockProxy proxy = MockProxy.start()) {
            app("localhost", implicitTls.port(), "TLS", join(outbound(), proxy(proxy))).run(ctx -> {
                assertNull(ctx.getStartupFailure());
                SendResult r = send(ctx);
                assertTrue(r.sent(), () -> "failed: " + r.failure());
                assertEquals(List.of("localhost:" + implicitTls.port()), proxy.targets());
                assertEquals(List.of(true), implicitTls.messagesOverTls);
            });
        }
    }

    @Test
    void theProxySignInIsSentAndAWrongOneIsTheOutboundRefusal() {
        needsUnchangedTls();
        try (MockProxy proxy = MockProxy.start().requireBasic("svc-proxy", "Proxy-Pw-SECRET-2")) {
            String[] signIn = join(outbound(), join(proxy(proxy), "platform.outbound.proxy.user=svc-proxy",
                    "platform.outbound.proxy.password-secret=" + PROXY_PASSWORD.value()));
            app("localhost", startTls.port(), "STARTTLS", signIn).run(ctx -> {
                assertNull(ctx.getStartupFailure());
                SendResult r = send(ctx);
                assertTrue(r.sent(), () -> "failed: " + r.failure());
                assertEquals(1, proxy.signInsAccepted());
            });
            secrets.put(PROXY_PASSWORD, "wrong");
            app("localhost", startTls.port(), "STARTTLS", signIn).run(ctx -> {
                SendResult r = send(ctx);
                assertEquals(FailureCode.MAIL_OUTBOUND_REFUSED, r.failure());
                assertFalse(r.failure().retryable());
            });
        }
    }

    @Test
    void microsoftSignInThroughTheProxyTheTokenRequestAndTheXoauth2LoginBoth() throws Exception {
        needsUnchangedTls();
        String directory = "11111111-2222-3333-4444-555555555555";
        List<String> tokenRequests = new java.util.concurrent.CopyOnWriteArrayList<>();
        com.sun.net.httpserver.HttpsServer microsoft = com.sun.net.httpserver.HttpsServer.create(
                new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
        microsoft.setHttpsConfigurator(new com.sun.net.httpserver.HttpsConfigurator(serverTls));
        microsoft.createContext("/" + directory + "/oauth2/v2.0/token", x -> {
            tokenRequests.add(x.getRequestMethod() + " " + x.getRequestURI().getPath());
            x.getRequestBody().readAllBytes();
            byte[] body = "{\"access_token\":\"tok-SECRET-3\",\"token_type\":\"Bearer\",\"expires_in\":3600}"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(200, body.length);
            try (var o = x.getResponseBody()) {
                o.write(body);
            }
        });
        microsoft.start();
        secrets.put(SecretRef.of("notifications/m365-app-secret"), "app-SECRET-value");
        try (MockProxy proxy = MockProxy.start()) {
            List<String> p = new ArrayList<>(List.of(N + "mail.host=localhost", N + "mail.port=" + startTls.port(),
                    N + "mail.security=STARTTLS", N + "mail.auth=OAUTH2_MICROSOFT",
                    N + "mail.oauth.directory-id=" + directory,
                    N + "mail.oauth.client-id=aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                    N + "mail.oauth.credential-type=SECRET",
                    N + "mail.oauth.credential-secret=notifications/m365-app-secret",
                    N + "mail.oauth.sender-mailbox=notifications@customer.example",
                    N + "mail.oauth.authority=https://localhost:" + microsoft.getAddress().getPort(),
                    N + "mail.from-address=notifications@customer.example", N + "mail.connect-timeout=3s",
                    N + "mail.read-timeout=3s"));
            p.addAll(List.of(join(outbound(), proxy(proxy))));
            DataSource ds = db.owner;
            new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(OutboundAutoConfiguration.class,
                            NotificationsAutoConfiguration.class))
                    .withBean(AppBeans.class, () -> new AppBeans())
                    .withBean(DataSource.class, () -> ds)
                    .withPropertyValues(p.toArray(String[]::new)).run(ctx -> {
                        assertNull(ctx.getStartupFailure());
                        SendResult r = send(ctx);
                        assertTrue(r.sent(), () -> "failed: " + r.failure());
                        assertEquals(List.of("POST /" + directory + "/oauth2/v2.0/token"), tokenRequests);
                        assertEquals(List.of("localhost:" + microsoft.getAddress().getPort(),
                                "localhost:" + startTls.port()), proxy.targets(), "both through the proxy, in order");
                        assertEquals(List.of("xoauth2 notifications@customer.example:tok-SECRET-3"),
                                startTls.logins, "the token as the XOAUTH2 login");
                        assertEquals(List.of(true), startTls.loginsOverTls, "the token only after STARTTLS");
                        assertEquals(List.of(true), startTls.messagesOverTls);
                    });
        } finally {
            microsoft.stop(0);
        }
    }

    @Test
    void directWithoutAProxyAndTheCertificateCheckedOnTheConfiguredName() {
        needsUnchangedTls();
        app("localhost", startTls.port(), "STARTTLS", outbound()).run(ctx -> {
            SendResult r = send(ctx);
            assertTrue(r.sent(), () -> "failed: " + r.failure());
        });
        // the certificate names localhost, not 127.0.0.1: refused after STARTTLS and on TLS from the start
        app("127.0.0.1", startTls.port(), "STARTTLS", outbound()).run(ctx ->
                assertEquals(FailureCode.MAIL_TLS_FAILED, send(ctx).failure()));
        app("127.0.0.1", implicitTls.port(), "TLS", outbound()).run(ctx ->
                assertEquals(FailureCode.MAIL_TLS_FAILED, send(ctx).failure()));
        assertTrue(startTls.logins.size() == 1, "no login on a refused certificate");
    }

    @Test
    void offByDefaultTheConnectionIsDirectAsBefore() {
        try (MockProxy proxy = MockProxy.start()) {
            app("localhost", startTls.port(), "STARTTLS", join(new String[]{
                    "platform.outbound.installation=ON_PREMISES", "platform.outbound.allow-internal-addresses=true",
                    "platform.outbound.private-ca-file=" + caFile}, proxy(proxy))).run(ctx -> {
                assertNull(ctx.getStartupFailure());
                send(ctx); // the JVM's trust only, as before: the private CA's server is not trusted
                assertEquals(List.of(), proxy.targets());
            });
        }
    }

    @Test
    void internalOrMetadataAddressesStopTheAppAtStart() {
        app("169.254.169.254", 587, "STARTTLS", outbound()).run(ctx -> {
            assertNotNull(ctx.getStartupFailure());
            assertTrue(message(ctx).contains(N + "mail.host"), message(ctx));
        });
        app("127.0.0.1", 587, "STARTTLS", "platform.outbound.installation=ON_PREMISES",
                N + "mail.via-outbound=true").run(ctx -> {
            assertNotNull(ctx.getStartupFailure());
            assertTrue(message(ctx).contains(N + "mail.host"), message(ctx));
        });
    }

    @Test
    void port25NeedsItsSettingAndNeverOnTheHostedService() {
        app("localhost", 25, "NONE", outbound()).run(ctx ->
                assertTrue(message(ctx).contains(N + "mail.port: 25"), message(ctx)));
        app("localhost", 587, "STARTTLS", N + "mail.allow-port-25=true").run(ctx ->
                assertTrue(message(ctx).contains(N + "mail.allow-port-25: only with"), message(ctx)));
        app("mail.customer.example", 25, "NONE", "platform.outbound.installation=HOSTED", N + "mail.via-outbound=true",
                N + "mail.allow-port-25=true").run(ctx ->
                assertTrue(message(ctx).contains(N + "mail.allow-port-25: never on the hosted service"),
                        message(ctx)));
        app("localhost", 25, "NONE", outbound(N + "mail.allow-port-25=true")).run(ctx ->
                assertNull(ctx.getStartupFailure()));
    }

    @Test
    void viaOutboundWithoutTheOutboundSettingsStopsTheApp() {
        app("localhost", startTls.port(), "STARTTLS", N + "mail.via-outbound=true").run(ctx -> {
            assertNotNull(ctx.getStartupFailure());
            assertTrue(message(ctx).contains(N + "mail.via-outbound"), message(ctx));
        });
    }

    @Test
    void noSecretInAnyStartUpProblem() {
        app("169.254.169.254", 25, "NONE", outbound()).run(ctx -> {
            String m = message(ctx);
            assertFalse(m.contains("Mail-Pw-SECRET-1") || m.contains("Proxy-Pw-SECRET-2"), m);
        });
    }

    private static String message(org.springframework.boot.test.context.assertj.AssertableApplicationContext ctx) {
        Throwable t = ctx.getStartupFailure();
        StringBuilder b = new StringBuilder();
        for (; t != null; t = t.getCause()) b.append(t.getMessage()).append('\n');
        return b.toString();
    }
}
