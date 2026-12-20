package com.documentplatform.syslog;

import com.documentplatform.integration.testkit.TestCertificates;
import com.documentplatform.outbound.ClientCertificate;
import com.documentplatform.outbound.Installation;
import com.documentplatform.syslog.testkit.MockCollector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class SendingTest {

    static final Installation ON_PREMISES = Installation.onPremises().withInternalAddresses(true);
    static final Duration WAIT = Duration.ofSeconds(10);

    final List<AutoCloseable> open = new ArrayList<>();

    @TempDir
    Path dir;

    @AfterEach
    void close() throws Exception {
        for (AutoCloseable c : open.reversed()) c.close();
    }

    <T extends AutoCloseable> T keep(T c) {
        open.add(c);
        return c;
    }

    static SyslogSettings settings(Installation installation, Destination... d) {
        return SyslogSettings.of("docapp", installation, List.of(d)).withHostname("app-host-01");
    }

    Syslog start(SyslogSettings s) {
        return keep(Syslog.start(s, List.of(EventTypesTest.SIGN_IN_REFUSED)));
    }

    /**
     * Whether something on this machine re-signs TLS to 127.0.0.1 (an antivirus does on the owner's laptop): the tests
     * that need a handshake to succeed are skipped there and must pass on CI.
     */
    static boolean intercepted(X509Certificate expected, int port) throws Exception {
        X509Certificate[] seen = new X509Certificate[1];
        SSLContext any = SSLContext.getInstance("TLS");
        any.init(null, new TrustManager[]{new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] chain, String type) {
            }

            public void checkServerTrusted(X509Certificate[] chain, String type) {
                seen[0] = chain[0];
            }

            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }}, null);
        try (SSLSocket s = (SSLSocket) any.getSocketFactory().createSocket("127.0.0.1", port)) {
            s.startHandshake();
        } catch (java.io.IOException refusedLater) {
            // a server that requires a client certificate may refuse after the server's certificate was seen
        }
        return !expected.equals(seen[0]);
    }

    @Test
    void plain_tcp_uses_octet_counting() throws Exception {
        MockCollector c = keep(MockCollector.tcp().start());
        Syslog s = start(settings(ON_PREMISES, Destination.tcp("local", "127.0.0.1", c.port()).withAllowPlain(true)));
        assertTrue(s.send(EventTypesTest.complete()).isEmpty());
        List<String> got = c.awaitMessages(1, WAIT);
        assertTrue(got.get(0).startsWith("<132>1 "), got.get(0));
        assertTrue(got.get(0).endsWith(" A sign-in was refused"), got.get(0));
        assertEquals(List.of(), c.framingErrors());
    }

    @Test
    void plain_tcp_can_use_line_feed_framing_for_old_collectors() throws Exception {
        MockCollector c = keep(MockCollector.tcpLineFeed().start());
        Syslog s = start(settings(ON_PREMISES, Destination.tcp("local", "127.0.0.1", c.port()).withAllowPlain(true)
                .withFraming(Framing.LF)));
        s.send(EventTypesTest.complete());
        s.send(EventTypesTest.complete());
        assertEquals(2, c.awaitMessages(2, WAIT).size());
        assertEquals(List.of(), c.framingErrors());
    }

    @Test
    void udp_sends_one_message_per_datagram() throws Exception {
        MockCollector c = keep(MockCollector.udp().start());
        Syslog s = start(settings(ON_PREMISES, Destination.udp("local", "127.0.0.1", c.port()).withAllowPlain(true)));
        s.send(EventTypesTest.complete());
        assertTrue(c.awaitMessages(1, WAIT).get(0).contains("SIGN_IN_REFUSED"));
    }

    @Test
    void messages_arrive_in_order_with_rising_sequence_numbers() throws Exception {
        MockCollector c = keep(MockCollector.tcp().start());
        Syslog s = start(settings(ON_PREMISES, Destination.tcp("local", "127.0.0.1", c.port()).withAllowPlain(true)));
        for (int i = 0; i < 50; i++) s.send(EventTypesTest.complete().with("attempts", i));
        List<String> got = c.awaitMessages(50, WAIT);
        for (int i = 0; i < 50; i++) {
            assertTrue(got.get(i).contains("[meta sequenceId=\"" + (i + 1) + "\"]"), got.get(i));
            assertTrue(got.get(i).contains("attempts=\"" + i + "\""), got.get(i));
        }
    }

    @Test
    void tls_trusts_the_installation_private_ca_and_checks_the_name() throws Exception {
        TestCertificates.Ca ca = TestCertificates.ca(dir, "test-ca");
        TestCertificates.Server server = TestCertificates.server(dir, ca, "collector", "dns:localhost,ip:127.0.0.1");
        MockCollector c = keep(MockCollector.tls(server.context()).start());
        assumeFalse(intercepted(server.certificate(), c.port()), "TLS to 127.0.0.1 is intercepted on this machine");
        Installation inst = ON_PREMISES.withPrivateCa(ca.pem());
        Syslog s = start(settings(inst, Destination.tls("siem", "localhost", c.port())));
        s.send(EventTypesTest.complete());
        assertTrue(c.awaitMessages(1, WAIT).get(0).contains("SIGN_IN_REFUSED"));
        assertEquals(List.of(), c.framingErrors());
    }

    @Test
    void tls_refuses_a_collector_whose_certificate_is_not_trusted() throws Exception {
        TestCertificates.Ca ca = TestCertificates.ca(dir, "test-ca");
        TestCertificates.Server server = TestCertificates.server(dir, ca, "collector", "dns:localhost,ip:127.0.0.1");
        MockCollector c = keep(MockCollector.tls(server.context()).start());
        Syslog s = start(settings(ON_PREMISES, Destination.tls("siem", "localhost", c.port())));
        s.send(EventTypesTest.complete());
        assertEquals(SyslogCode.SYS_TLS_REFUSED, Await.lastCode(s, "siem", WAIT));
        assertEquals(List.of(), c.messages());
    }

    @Test
    void tls_refuses_a_collector_whose_certificate_names_another_host() throws Exception {
        TestCertificates.Ca ca = TestCertificates.ca(dir, "test-ca");
        TestCertificates.Server server = TestCertificates.server(dir, ca, "collector", "dns:other.example");
        MockCollector c = keep(MockCollector.tls(server.context()).start());
        Syslog s = start(settings(ON_PREMISES.withPrivateCa(ca.pem()), Destination.tls("siem", "localhost", c.port())));
        s.send(EventTypesTest.complete());
        assertEquals(SyslogCode.SYS_TLS_REFUSED, Await.lastCode(s, "siem", WAIT));
        assertEquals(List.of(), c.messages());
    }

    @Test
    void tls_presents_the_client_certificate_when_the_collector_requires_one() throws Exception {
        TestCertificates.Ca ca = TestCertificates.ca(dir, "test-ca");
        TestCertificates.Credential client = TestCertificates.credential(dir, "app", 0, 30);
        TestCertificates.Server server = TestCertificates.serverTrusting(dir, ca, "collector",
                "dns:localhost,ip:127.0.0.1", client.certificate());
        MockCollector c = keep(MockCollector.tlsRequiringClient(server.context()).start());
        Installation inst = ON_PREMISES.withPrivateCa(ca.pem());

        Syslog without = start(settings(inst, Destination.tls("siem", "localhost", c.port())));
        without.send(EventTypesTest.complete());
        assertEquals(SyslogCode.SYS_TLS_REFUSED, Await.lastCode(without, "siem", WAIT));
        without.close();

        assumeFalse(intercepted(server.certificate(), c.port()), "TLS to 127.0.0.1 is intercepted on this machine");
        ClientCertificate cert = ClientCertificate.of(client.key(), List.of(client.certificate()));
        Syslog with = start(settings(inst, Destination.tls("siem", "localhost", c.port()).withClientCertificate(cert)));
        with.send(EventTypesTest.complete());
        assertEquals(1, c.awaitMessages(1, WAIT).size());
        assertEquals(1, c.clientCertificates().size());
    }
}
