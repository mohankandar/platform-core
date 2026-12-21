package com.documentplatform.identity.signin;

import com.documentplatform.identity.signin.TestReport.Code;
import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.InMemoryListenerConfig;
import com.unboundid.ldap.sdk.Entry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The LDAP test sign-in against an in-memory directory on 127.0.0.1 (UnboundID, tests only) under made-up names:
 * ldaps, StartTLS and plain listeners, a service account, people and groups. Every connection goes through the
 * {@link DirectorySockets} port, which maps the configured name to the test server and records what was asked.
 */
class LdapTestSignInTest {

    static final String HOST = "ldap.customer.example";
    static final String BASE = "dc=customer,dc=example";
    static final String BIND_DN = "cn=platform-test,ou=service," + BASE;
    static final String BIND_SECRET = "made-up-bind-secret";
    static final String USER = "pat.example";

    @TempDir
    static Path dir;
    static InMemoryDirectoryServer server;
    static InMemoryDirectoryServer noStartTls;
    static SSLSocketFactory trusting;
    static SSLSocketFactory trustingOtherName;
    /** Something on this machine re-signs TLS that starts with the first byte (ldaps) to 127.0.0.1. */
    static boolean intercepted;

    /** The port each name and scheme reaches; filled per listener. */
    final Map<String, Integer> ports = new ConcurrentHashMap<>();
    final List<String> asked = new CopyOnWriteArrayList<>();
    SSLSocketFactory tls = trusting;
    IOException refuse;
    /** Every byte the client wrote, on every connection (TLS records once TLS is on). */
    final java.io.ByteArrayOutputStream wire = new java.io.ByteArrayOutputStream();

    final DirectorySockets sockets = new DirectorySockets() {
        @Override
        public Socket open(String host, int port, Duration connectTimeout) throws IOException {
            asked.add(host + ":" + port);
            if (refuse != null) throw refuse;
            Integer real = ports.get(host + ":" + port);
            if (real == null) throw new IOException("no such test server");
            Socket s = new Recording(wire);
            s.connect(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), real),
                    (int) connectTimeout.toMillis());
            return s;
        }

        @Override
        public SSLSocketFactory tls() {
            return tls;
        }
    };

    @BeforeAll
    static void directory() throws Exception {
        Path right = keystore("right", "dns:" + HOST);
        Path wrong = keystore("wrong", "dns:other.example");
        SSLContext serverTls = serverContext(right);
        trusting = clientContext(right).getSocketFactory();
        trustingOtherName = clientContext(wrong).getSocketFactory();

        server = start(serverTls, List.of(
                InMemoryListenerConfig.createLDAPSConfig("ldaps", InetAddress.getLoopbackAddress(), 0,
                        serverTls.getServerSocketFactory(), null),
                InMemoryListenerConfig.createLDAPConfig("starttls", InetAddress.getLoopbackAddress(), 0,
                        serverTls.getSocketFactory())));
        noStartTls = start(serverContext(wrong), List.of(
                InMemoryListenerConfig.createLDAPConfig("plain", InetAddress.getLoopbackAddress(), 0, null)));
        intercepted = !presented(server.getListenPort("ldaps")).equals(load(right).getCertificate("right"));
    }

    /** The ldaps checks need the server's own certificate; skipped where TLS to 127.0.0.1 is re-signed. */
    static void needsUnchangedTls() {
        org.junit.jupiter.api.Assumptions.assumeFalse(intercepted, "TLS to 127.0.0.1 is intercepted on this machine");
    }

    static InMemoryDirectoryServer start(SSLContext tls, List<InMemoryListenerConfig> listeners) throws Exception {
        InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig(BASE);
        config.setSchema(null);
        config.setListenerConfigs(listeners);
        config.addAdditionalBindCredentials(BIND_DN, BIND_SECRET);
        InMemoryDirectoryServer s = new InMemoryDirectoryServer(config);
        s.add(new Entry("dn: " + BASE, "objectClass: top", "objectClass: domain", "dc: customer"));
        s.add(new Entry("dn: ou=people," + BASE, "objectClass: organizationalUnit", "ou: people"));
        s.add(new Entry("dn: ou=groups," + BASE, "objectClass: organizationalUnit", "ou: groups"));
        s.add(new Entry("dn: uid=" + USER + ",ou=people," + BASE, "objectClass: inetOrgPerson", "uid: " + USER,
                "cn: Pat Example", "sn: Example", "mail: pat@customer.example",
                "memberOf: cn=readers,ou=groups," + BASE, "memberOf: cn=writers,ou=groups," + BASE));
        s.add(new Entry("dn: uid=lee.example,ou=people," + BASE, "objectClass: inetOrgPerson", "uid: lee.example",
                "cn: Lee Example", "sn: Example", "mail: shared@customer.example"));
        s.add(new Entry("dn: uid=kim.example,ou=people," + BASE, "objectClass: inetOrgPerson", "uid: kim.example",
                "cn: Kim Example", "sn: Example", "mail: shared@customer.example"));
        s.add(new Entry("dn: cn=readers,ou=groups," + BASE, "objectClass: groupOfNames", "cn: readers",
                "member: uid=" + USER + ",ou=people," + BASE, "memberOf: cn=everyone,ou=groups," + BASE));
        s.add(new Entry("dn: cn=writers,ou=groups," + BASE, "objectClass: groupOfNames", "cn: writers",
                "member: uid=" + USER + ",ou=people," + BASE));
        s.add(new Entry("dn: cn=everyone,ou=groups," + BASE, "objectClass: groupOfNames", "cn: everyone",
                "member: cn=readers,ou=groups," + BASE, "memberOf: cn=all-staff,ou=groups," + BASE));
        s.add(new Entry("dn: cn=all-staff,ou=groups," + BASE, "objectClass: groupOfNames", "cn: all-staff",
                "member: cn=everyone,ou=groups," + BASE));
        s.add(new Entry("dn: ou=elsewhere,ou=people," + BASE, "objectClass: referral",
                "objectClass: extensibleObject", "ou: elsewhere", "ref: ldap://referral.example:389/" + BASE));
        s.startListening();
        return s;
    }

    @AfterAll
    static void stop() {
        if (server != null) server.shutDown(true);
        if (noStartTls != null) noStartTls.shutDown(true);
    }

    LdapTestSignIn signIn() {
        return new LdapTestSignIn(sockets, Duration.ofSeconds(5), Duration.ofSeconds(5));
    }

    LdapTarget ldaps() {
        ports.put(HOST + ":636", server.getListenPort("ldaps"));
        return LdapTarget.ldaps(HOST, 636, BIND_DN, BASE, "(uid={0})", USER, LdapTarget.Groups.attribute("memberOf"));
    }

    /** The target most checks use: StartTLS, so they also run where ldaps to 127.0.0.1 is intercepted. */
    LdapTarget target() {
        return startTls();
    }

    LdapTarget startTls() {
        ports.put(HOST + ":389", server.getListenPort("starttls"));
        return LdapTarget.startTls(HOST, 389, BIND_DN, BASE, "(uid={0})", USER,
                LdapTarget.Groups.attribute("memberOf"));
    }

    static char[] password() {
        return BIND_SECRET.toCharArray();
    }

    // ---- What passes ----

    @Test
    void ldapsWithTheNameCheckedBindsFindsOneUserAndCountsTheGroups() {
        needsUnchangedTls();
        TestReport r = signIn().test(ldaps(), password());
        assertTrue(r.passed(), r.message());
        assertTrue(r.message().contains("2 group"), r.message());
        assertEquals(List.of(HOST + ":636"), asked, "the configured name goes to the port, once");
    }

    @Test
    void startTlsIsNegotiatedBeforeTheBindOnTheSameConnection() {
        TestReport r = signIn().test(startTls(), password());
        assertTrue(r.passed(), r.message());
        assertTrue(r.message().contains("2 group"), r.message());
        assertEquals(List.of(HOST + ":389"), asked, "one connection");
        String sent = wire.toString(java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTrue(sent.contains("1.3.6.1.4.1.1466.20037"), "the StartTLS request goes in the clear");
        assertFalse(sent.contains(BIND_DN), "the bind is inside TLS");
        assertFalse(sent.contains(BIND_SECRET), "the password never travels in the clear");
        assertFalse(sent.contains(USER), "nor the search");
    }

    @Test
    void jndiIsNeverAskedForItsOwnConnectTimeoutSoEveryConnectionGoesThroughDirectorySockets() {
        for (LdapTarget t : List.of(ldaps(), startTls())) {
            var env = signIn().environment(t);
            assertFalse(env.containsKey("com.sun.jndi.ldap.connect.timeout"), env.keySet().toString());
            assertEquals(com.documentplatform.identity.signin.internal.DirectorySocketFactory.class.getName(),
                    env.get("java.naming.ldap.factory.socket"));
        }
    }

    @Test
    void groupsFromAGroupSearchAreCountedToo() {
        LdapTarget t = target().withGroups(LdapTarget.Groups.search("ou=groups," + BASE, "(member={0})"));
        TestReport r = signIn().test(t, password());
        assertTrue(r.passed(), r.message());
        assertTrue(r.message().contains("2 group"), r.message());
    }

    @Test
    void nestedGroupsAreFollowedOnlyWhenAsked() {
        TestReport byAttribute = signIn().test(target().withGroups(LdapTarget.Groups.attribute("memberOf")
                .nested()), password());
        assertTrue(byAttribute.message().contains("4 group"), byAttribute.message());
        TestReport bySearch = signIn().test(target().withGroups(LdapTarget.Groups.search("ou=groups," + BASE,
                "(member={0})").nested()), password());
        assertTrue(bySearch.message().contains("4 group"), bySearch.message());
    }

    @Test
    void aUserWithNoGroupsPassesWithANote() {
        TestReport r = signIn().test(target().withTestUser("lee.example"), password());
        assertTrue(r.passed(), r.message());
        assertEquals("NO_GROUPS", r.reason());
    }

    @Test
    void plainLdapOnThisMachineIsAllowedOnlyForALocalTest() {
        ports.put("127.0.0.1:389", noStartTls.getListenPort("plain"));
        LdapTarget plain = LdapTarget.plain("127.0.0.1", 389, BIND_DN, BASE, "(uid={0})", USER,
                LdapTarget.Groups.attribute("memberOf"));
        assertEquals(Code.IDN_TEST_LDAP_TLS_REQUIRED, signIn().test(plain, password()).failure());
        assertTrue(asked.isEmpty(), "refused before connecting");
        assertTrue(signIn().test(plain, password(), true).passed());
    }

    // ---- What fails ----

    @Test
    void plainLdapAnywhereElseIsRefusedBeforeConnecting() {
        LdapTarget plain = LdapTarget.plain(HOST, 389, BIND_DN, BASE, "(uid={0})", USER,
                LdapTarget.Groups.attribute("memberOf"));
        TestReport r = signIn().test(plain, password(), true);
        assertEquals(Code.IDN_TEST_LDAP_TLS_REQUIRED, r.failure());
        assertTrue(asked.isEmpty());
    }

    @Test
    void aServerWithoutStartTlsIsTlsRequired() {
        ports.put(HOST + ":389", noStartTls.getListenPort("plain"));
        TestReport r = signIn().test(LdapTarget.startTls(HOST, 389, BIND_DN, BASE, "(uid={0})", USER,
                LdapTarget.Groups.attribute("memberOf")), password());
        assertEquals(Code.IDN_TEST_LDAP_TLS_REQUIRED, r.failure());
    }

    @Test
    void aCertificateForAnotherNameIsRefused() {
        String other = "ldap2.customer.example";
        ports.put(other + ":636", server.getListenPort("ldaps"));
        ports.put(other + ":389", server.getListenPort("starttls"));
        LdapTarget.Groups g = LdapTarget.Groups.attribute("memberOf");
        assertEquals(Code.IDN_TEST_LDAP_CERTIFICATE_REFUSED, signIn().test(LdapTarget.startTls(other, 389, BIND_DN,
                BASE, "(uid={0})", USER, g), password()).failure(), "trusted, but issued to another name");
        needsUnchangedTls();
        assertEquals(Code.IDN_TEST_LDAP_CERTIFICATE_REFUSED, signIn().test(LdapTarget.ldaps(other, 636, BIND_DN,
                BASE, "(uid={0})", USER, g), password()).failure());
    }

    @Test
    void aCertificateThatIsNotTrustedIsRefused() {
        tls = trustingOtherName;
        assertEquals(Code.IDN_TEST_LDAP_CERTIFICATE_REFUSED, signIn().test(startTls(), password()).failure());
        assertEquals(Code.IDN_TEST_LDAP_CERTIFICATE_REFUSED, signIn().test(ldaps(), password()).failure());
        tls = null;
        assertEquals(Code.IDN_TEST_LDAP_CERTIFICATE_REFUSED, signIn().test(ldaps(), password()).failure(),
                "the Java runtime's own trust does not know the test certificate");
    }

    @Test
    void aWrongPasswordIsBindRefused() {
        TestReport r = signIn().test(target(), "not-the-secret".toCharArray());
        assertEquals(Code.IDN_TEST_LDAP_BIND_REFUSED, r.failure());
        assertEquals(Code.IDN_TEST_LDAP_BIND_REFUSED, signIn().test(target(), new char[0]).failure(),
                "an empty password is an anonymous bind");
        assertTrue(asked.size() == 1, "the empty one is refused before connecting");
    }

    @Test
    void noUserAndTwoUsersAreTheirOwnFailures() {
        assertEquals(Code.IDN_TEST_LDAP_USER_NOT_FOUND,
                signIn().test(target().withTestUser("nobody.example"), password()).failure());
        TestReport two = signIn().test(LdapTarget.startTls(HOST, 389, BIND_DN, BASE, "(mail={0})",
                "shared@customer.example", LdapTarget.Groups.attribute("memberOf")), password());
        assertEquals(Code.IDN_TEST_LDAP_USER_NOT_UNIQUE, two.failure());
    }

    @Test
    void theTestUserIsEscapedInTheFilter() {
        TestReport r = signIn().test(target().withTestUser("*"), password());
        assertEquals(Code.IDN_TEST_LDAP_USER_NOT_FOUND, r.failure(), "a star matches no one, it is not a wildcard");
        TestReport injected = signIn().test(target().withTestUser(USER + ")(uid=*"), password());
        assertEquals(Code.IDN_TEST_LDAP_USER_NOT_FOUND, injected.failure());
    }

    @Test
    void referralsAreNeverFollowed() {
        ports.put(HOST + ":389", server.getListenPort("starttls"));
        TestReport r = signIn().test(LdapTarget.startTls(HOST, 389, BIND_DN, "ou=elsewhere,ou=people," + BASE,
                "(uid={0})", USER, LdapTarget.Groups.attribute("memberOf")), password());
        assertFalse(r.passed());
        assertTrue(asked.stream().allMatch(a -> a.startsWith(HOST + ":")), asked.toString());
    }

    @Test
    void anAddressTheRulesRefuseIsUnreachableWithTheReason() {
        refuse = new DirectorySockets.Refused("OUT_ADDRESS_BLOCKED");
        TestReport r = signIn().test(target(), password());
        assertEquals(Code.IDN_TEST_LDAP_UNREACHABLE, r.failure());
        assertEquals("OUT_ADDRESS_BLOCKED", r.reason());
        refuse = new IOException("connection refused");
        TestReport down = signIn().test(target(), password());
        assertEquals(Code.IDN_TEST_LDAP_UNREACHABLE, down.failure());
        assertEquals("CANT_CONNECT", down.reason());
    }

    @Test
    void aServerThatNeverAnswersIsATimeout() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            List<Socket> held = new ArrayList<>();
            Thread accept = Thread.ofVirtual().start(() -> {
                try {
                    while (true) held.add(silent.accept());
                } catch (IOException ignored) {
                    // closed
                }
            });
            ports.put(HOST + ":636", silent.getLocalPort());
            long start = System.nanoTime();
            TestReport r = new LdapTestSignIn(sockets, Duration.ofSeconds(2), Duration.ofMillis(700))
                    .test(LdapTarget.ldaps(HOST, 636, BIND_DN, BASE, "(uid={0})", USER,
                            LdapTarget.Groups.attribute("memberOf")), password());
            assertEquals(Code.IDN_TEST_LDAP_TIMEOUT, r.failure(), r.message());
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
            silent.close();
            accept.join(2000);
            for (Socket s : held) s.close();
        }
    }

    // ---- What is never kept or shown ----

    @Test
    void thePasswordIsNeverKeptOrShownAndReportsHoldCountsOnly() {
        char[] pw = password();
        List<TestReport> reports = List.of(signIn().test(target(), pw),
                signIn().test(target(), "not-the-secret".toCharArray()),
                signIn().test(target().withTestUser("nobody.example"), password()));
        assertArrayEquals(BIND_SECRET.toCharArray(), pw, "the caller's array is the caller's to wipe");
        for (TestReport r : reports) {
            String all = r.message() + r.reason() + r;
            for (String secret : List.of(BIND_SECRET, "not-the-secret", USER, "nobody.example", "Pat Example",
                    "pat@customer.example", "readers", "writers", BIND_DN, BASE, HOST)) {
                assertFalse(all.contains(secret), secret + " in " + all);
            }
        }
        LdapTestSignIn s = signIn();
        assertFalse(s.toString().contains(BIND_SECRET));
        assertFalse(target().toString().contains(USER), "the target never prints the test user");
        assertFalse(target().toString().contains(HOST), "nor the server");
    }

    @Test
    void aTargetChecksItsSettings() {
        LdapTarget.Groups g = LdapTarget.Groups.attribute("memberOf");
        assertThrows(IllegalArgumentException.class, () -> LdapTarget.ldaps(HOST, 636, BIND_DN, BASE, "(uid=x)",
                USER, g), "no {0}");
        assertThrows(IllegalArgumentException.class, () -> LdapTarget.ldaps(HOST, 636, BIND_DN, BASE,
                "(|(uid={0})(mail={0}))", USER, g), "{0} twice");
        assertThrows(IllegalArgumentException.class, () -> LdapTarget.ldaps(HOST, 636, BIND_DN, BASE,
                "(uid={1})", USER, g));
        assertThrows(IllegalArgumentException.class, () -> LdapTarget.ldaps(HOST, 0, BIND_DN, BASE, "(uid={0})",
                USER, g));
        assertThrows(IllegalArgumentException.class, () -> LdapTarget.ldaps(" ", 636, BIND_DN, BASE, "(uid={0})",
                USER, g));
        assertThrows(IllegalArgumentException.class, () -> LdapTarget.Groups.search(BASE, "(member=x)"));
    }

    // ---- Helpers ----

    /** A plain socket that keeps a copy of every byte written (TLS layered on it writes through it too). */
    static final class Recording extends Socket {
        private final java.io.ByteArrayOutputStream copy;

        Recording(java.io.ByteArrayOutputStream copy) {
            this.copy = copy;
        }

        @Override
        public java.io.OutputStream getOutputStream() throws IOException {
            java.io.OutputStream out = super.getOutputStream();
            return new java.io.FilterOutputStream(out) {
                @Override
                public void write(int b) throws IOException {
                    synchronized (copy) {
                        copy.write(b);
                    }
                    out.write(b);
                }

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    synchronized (copy) {
                        copy.write(b, off, len);
                    }
                    out.write(b, off, len);
                }
            };
        }
    }

    /** The certificate a TLS server on 127.0.0.1 presents, whoever signed it. */
    static java.security.cert.Certificate presented(int port) throws Exception {
        java.util.concurrent.atomic.AtomicReference<java.security.cert.Certificate> seen =
                new java.util.concurrent.atomic.AtomicReference<>();
        SSLContext any = SSLContext.getInstance("TLS");
        any.init(null, new javax.net.ssl.TrustManager[]{new javax.net.ssl.X509TrustManager() {
            public void checkClientTrusted(java.security.cert.X509Certificate[] c, String a) {
            }

            public void checkServerTrusted(java.security.cert.X509Certificate[] c, String a) {
                seen.set(c[0]);
            }

            public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                return new java.security.cert.X509Certificate[0];
            }
        }}, null);
        try (javax.net.ssl.SSLSocket s = (javax.net.ssl.SSLSocket) any.getSocketFactory()
                .createSocket(InetAddress.getLoopbackAddress(), port)) {
            s.startHandshake();
        }
        return seen.get();
    }

    static Path keystore(String name, String san) throws Exception {
        Path store = dir.resolve(name + ".p12");
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process p = new ProcessBuilder(List.of(keytool, "-genkeypair", "-alias", name, "-keyalg", "RSA", "-keysize",
                "2048", "-dname", "CN=made-up " + name, "-ext", "SAN=" + san, "-validity", "30", "-storetype",
                "PKCS12", "-keystore", store.toString(), "-storepass", "changeit", "-keypass", "changeit"))
                .redirectErrorStream(true).start();
        byte[] out = p.getInputStream().readAllBytes();
        if (!p.waitFor(60, TimeUnit.SECONDS) || p.exitValue() != 0) {
            throw new IOException("keytool failed: " + new String(out));
        }
        return store;
    }

    static KeyStore load(Path store) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(store)) {
            ks.load(in, "changeit".toCharArray());
        }
        return ks;
    }

    static SSLContext serverContext(Path store) throws Exception {
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(load(store), "changeit".toCharArray());
        SSLContext c = SSLContext.getInstance("TLS");
        c.init(kmf.getKeyManagers(), null, null);
        return c;
    }

    static SSLContext clientContext(Path store) throws Exception {
        KeyStore trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        KeyStore ks = load(store);
        String alias = ks.aliases().nextElement();
        trust.setCertificateEntry("ca", ks.getCertificate(alias));
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trust);
        SSLContext c = SSLContext.getInstance("TLS");
        c.init(null, tmf.getTrustManagers(), null);
        return c;
    }
}
