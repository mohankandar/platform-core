package com.documentplatform.identity.signin;

import com.documentplatform.identity.signin.TestReport.Code;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.crypto.dsig.CanonicalizationMethod;
import javax.xml.crypto.dsig.DigestMethod;
import javax.xml.crypto.dsig.Reference;
import javax.xml.crypto.dsig.SignatureMethod;
import javax.xml.crypto.dsig.SignedInfo;
import javax.xml.crypto.dsig.Transform;
import javax.xml.crypto.dsig.XMLSignature;
import javax.xml.crypto.dsig.XMLSignatureFactory;
import javax.xml.crypto.dsig.dom.DOMSignContext;
import javax.xml.crypto.dsig.keyinfo.KeyInfo;
import javax.xml.crypto.dsig.keyinfo.KeyInfoFactory;
import javax.xml.crypto.dsig.keyinfo.X509Data;
import javax.xml.crypto.dsig.spec.C14NMethodParameterSpec;
import javax.xml.crypto.dsig.spec.TransformParameterSpec;
import javax.xml.crypto.dsig.spec.XPathFilterParameterSpec;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The SAML test sign-in's checks, one failure code at a time, on made-up metadata built and signed here with the JDK's
 * own XML signature. Certificates come from keytool; nothing is a real key or a real customer.
 */
class SamlTestSignInTest {

    static final String MD = "urn:oasis:names:tc:SAML:2.0:metadata";
    static final String SAML = "urn:oasis:names:tc:SAML:2.0:assertion";
    static final String ENTITY = "https://idp.customer.example/saml";
    static final String GROUPS = "memberOf";
    static final String SSO = "https://idp.customer.example/saml/sso";
    static final URI ADDRESS = URI.create("https://idp.customer.example/saml/metadata");

    @TempDir
    static Path dir;
    static Credential idp;
    static Credential signer;
    static Credential expired;
    static Credential notYet;

    final Map<String, Object[]> pages = new ConcurrentHashMap<>();
    final List<String> fetched = new ArrayList<>();
    final IssuerFetch fetch = (uri, max, local) -> {
        fetched.add(uri + " max=" + max + (local ? " local" : ""));
        Object[] page = pages.get(uri.toString());
        if (page == null) throw new IssuerFetch.Refused("OUT_CANT_CONNECT");
        return new IssuerFetch.Response((Integer) page[0], (byte[]) page[1]);
    };

    @BeforeAll
    static void certificates() throws Exception {
        idp = make("idp", -1, 365);
        signer = make("federation", -1, 365);
        expired = make("old", -400, 30);
        notYet = make("next", 30, 365);
    }

    SamlTestSignIn signIn() {
        return new SamlTestSignIn(fetch, Clock.systemUTC());
    }

    static SamlTarget given(byte[] metadata) {
        return SamlTarget.given(metadata, ENTITY, GROUPS);
    }

    // ---- What passes ----

    @Test
    void unsignedMetadataGivenByItPassesAndSaysItIsNotSigned() {
        TestReport r = signIn().test(given(Meta.of().bytes()));
        assertTrue(r.passed(), r.message());
        assertEquals("UNSIGNED", r.reason());
        assertFalse(r.tokenChecked());
        assertTrue(fetched.isEmpty(), "nothing is fetched for metadata IT gave");
    }

    @Test
    void metadataSignedByThePinnedCertificatePassesWithNoReason() throws Exception {
        byte[] signed = Meta.of().attributes(GROUPS).signed(signer);
        TestReport r = signIn().test(given(signed).withPinnedCertificate(sha256(signer.certificate())));
        assertTrue(r.passed(), r.message());
        assertNull(r.reason());
    }

    @Test
    void aSignatureThatVerifiesWithItsOwnCertificateOnlyIsNeverAPassOnTrust() throws Exception {
        TestReport r = signIn().test(given(Meta.of().signed(signer)));
        assertTrue(r.passed(), r.message());
        assertEquals("SIGNED_BY_ITSELF", r.reason(), "verified, but against the certificate it carries itself");
    }

    @Test
    void thePinMayBeWrittenWithColonsAndInUpperCase() throws Exception {
        String pin = HexFormat.ofDelimiter(":").withUpperCase().formatHex(
                MessageDigest.getInstance("SHA-256").digest(signer.certificate().getEncoded()));
        TestReport r = signIn().test(given(Meta.of().attributes(GROUPS).signed(signer)).withPinnedCertificate(pin));
        assertTrue(r.passed(), r.message());
        assertNull(r.reason());
    }

    @Test
    void metadataFetchedFromItsAddressIsReadThroughTheFetchWithTheSizeLimit() {
        pages.put(ADDRESS.toString(), new Object[]{200, Meta.of().bytes()});
        TestReport r = signIn().test(SamlTarget.fetched(ADDRESS, ENTITY, GROUPS));
        assertTrue(r.passed(), r.message());
        assertEquals(List.of(ADDRESS + " max=" + SamlTestSignIn.MAX_METADATA_BYTES), fetched);
    }

    @Test
    void aSigningCertificateRolloverPassesWhileOneCertificateIsInItsDates() {
        TestReport r = signIn().test(given(Meta.of().certificates(expired, idp, notYet).bytes()));
        assertTrue(r.passed(), r.message());
    }

    @Test
    void theGroupsAttributeListedPassesAndNotListedIsANoteNotAFailure() throws Exception {
        String pin = sha256(signer.certificate());
        TestReport listed = signIn().test(given(Meta.of().attributes(GROUPS, "mail").signed(signer))
                .withPinnedCertificate(pin));
        assertTrue(listed.passed(), listed.message());
        assertNull(listed.reason());
        TestReport missing = signIn().test(given(Meta.of().attributes("mail").signed(signer))
                .withPinnedCertificate(pin));
        assertTrue(missing.passed(), missing.message());
        assertEquals("GROUPS_ATTRIBUTE_NOT_LISTED", missing.reason());
    }

    @Test
    void anHttpSingleSignOnAddressOnThisMachinePassesOnlyForALocalTest() {
        byte[] local = Meta.of().sso("http://localhost:8180/saml/sso").bytes();
        assertEquals(Code.IDN_TEST_SAML_SSO_NOT_HTTPS, signIn().test(given(local)).failure());
        assertTrue(signIn().test(given(local), true).passed());
    }

    // ---- Fetching ----

    @Test
    void anAddressThatCannotBeFetchedIsUnreachableWithTheReason() {
        TestReport refused = signIn().test(SamlTarget.fetched(ADDRESS, ENTITY, GROUPS));
        assertEquals(Code.IDN_TEST_SAML_METADATA_UNREACHABLE, refused.failure());
        assertEquals("OUT_CANT_CONNECT", refused.reason());

        pages.put(ADDRESS.toString(), new Object[]{404, new byte[0]});
        TestReport missing = signIn().test(SamlTarget.fetched(ADDRESS, ENTITY, GROUPS));
        assertEquals(Code.IDN_TEST_SAML_METADATA_UNREACHABLE, missing.failure());
        assertEquals("HTTP_404", missing.reason());
    }

    @Test
    void anHttpAddressIsFetchedOnlyOnThisMachineForALocalTest() {
        URI http = URI.create("http://idp.customer.example/saml/metadata");
        TestReport r = signIn().test(SamlTarget.fetched(http, ENTITY, GROUPS), true);
        assertEquals(Code.IDN_TEST_SAML_METADATA_UNREACHABLE, r.failure());
        assertEquals("HTTP_NOT_ALLOWED", r.reason());
        assertTrue(fetched.isEmpty(), "refused before any call");

        URI local = URI.create("http://127.0.0.1:8180/saml/metadata");
        pages.put(local.toString(), new Object[]{200, Meta.of().bytes()});
        assertEquals("HTTP_NOT_ALLOWED", signIn().test(SamlTarget.fetched(local, ENTITY, GROUPS)).reason());
        assertTrue(signIn().test(SamlTarget.fetched(local, ENTITY, GROUPS), true).passed());
        assertEquals(List.of(local + " max=" + SamlTestSignIn.MAX_METADATA_BYTES + " local"), fetched);
    }

    // ---- The document ----

    @Test
    void metadataThatIsNotMetadataIsInvalid() {
        for (String text : List.of("not xml at all", "<html><body>login</body></html>",
                "<md:EntityDescriptor xmlns:md=\"" + MD + "\" entityID=\"" + ENTITY + "\"/>",
                "<md:EntitiesDescriptor xmlns:md=\"" + MD + "\"/>")) {
            TestReport r = signIn().test(given(text.getBytes(StandardCharsets.UTF_8)));
            assertEquals(Code.IDN_TEST_SAML_METADATA_INVALID, r.failure(), text);
        }
    }

    @Test
    void aDocumentTypeOrAnExternalEntityIsRefusedAndNeverRead() throws IOException {
        Path secret = Files.writeString(dir.resolve("outside.txt"), "made-up file outside the metadata");
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE md:EntityDescriptor [<!ENTITY x SYSTEM \""
                + secret.toUri() + "\">]>" + new String(Meta.of().entityId("&x;").bytes(), StandardCharsets.UTF_8)
                .replaceFirst("<\\?xml[^>]*\\?>", "");
        TestReport r = signIn().test(given(xxe.getBytes(StandardCharsets.UTF_8)));
        assertEquals(Code.IDN_TEST_SAML_METADATA_INVALID, r.failure());
        assertFalse(r.message().contains("made-up file"));
    }

    @Test
    void metadataOverTheSizeLimitIsInvalid() {
        byte[] big = new byte[SamlTestSignIn.MAX_METADATA_BYTES + 1];
        assertEquals(Code.IDN_TEST_SAML_METADATA_INVALID, signIn().test(given(big)).failure());
    }

    @Test
    void anotherEntityIdIsAMismatch() {
        TestReport r = signIn().test(given(Meta.of().entityId("https://other.example/saml").bytes()));
        assertEquals(Code.IDN_TEST_SAML_ENTITY_ID_MISMATCH, r.failure());
    }

    @Test
    void noSigningCertificateIsInvalid() {
        assertEquals(Code.IDN_TEST_SAML_METADATA_INVALID,
                signIn().test(given(Meta.of().certificates().bytes())).failure());
    }

    @Test
    void signingCertificatesAllOutsideTheirDatesAreExpired() {
        assertEquals(Code.IDN_TEST_SAML_CERTIFICATE_EXPIRED,
                signIn().test(given(Meta.of().certificates(expired).bytes())).failure());
        assertEquals(Code.IDN_TEST_SAML_CERTIFICATE_EXPIRED,
                signIn().test(given(Meta.of().certificates(notYet).bytes())).failure(), "not valid yet");
    }

    @Test
    void aSingleSignOnAddressThatIsNotHttpsIsRefusedAndNoneAtAllIsInvalid() {
        assertEquals(Code.IDN_TEST_SAML_SSO_NOT_HTTPS,
                signIn().test(given(Meta.of().sso("http://idp.customer.example/sso").bytes())).failure());
        assertEquals(Code.IDN_TEST_SAML_METADATA_INVALID,
                signIn().test(given(Meta.of().sso(null).bytes())).failure());
    }

    // ---- The signature ----

    @Test
    void aChangeAfterSigningBreaksTheSignature() throws Exception {
        String signed = new String(Meta.of().signed(signer), StandardCharsets.UTF_8);
        byte[] changed = signed.replace(SSO, "https://attacker.example/sso").getBytes(StandardCharsets.UTF_8);
        TestReport r = signIn().test(given(changed).withPinnedCertificate(sha256(signer.certificate())));
        assertEquals(Code.IDN_TEST_SAML_SIGNATURE_INVALID, r.failure());
    }

    @Test
    void aSignatureByAnotherCertificateThanThePinnedOneIsInvalid() throws Exception {
        TestReport r = signIn().test(given(Meta.of().signed(idp)).withPinnedCertificate(sha256(signer.certificate())));
        assertEquals(Code.IDN_TEST_SAML_SIGNATURE_INVALID, r.failure());
    }

    @Test
    void aPinnedCertificateWithUnsignedMetadataIsInvalid() throws Exception {
        TestReport r = signIn().test(given(Meta.of().bytes()).withPinnedCertificate(sha256(signer.certificate())));
        assertEquals(Code.IDN_TEST_SAML_SIGNATURE_INVALID, r.failure());
    }

    @Test
    void aSha1SignatureIsRefused() throws Exception {
        byte[] sha1 = Meta.of().signed(signer, SignatureMethod.RSA_SHA1, DigestMethod.SHA1, "");
        TestReport r = signIn().test(given(sha1).withPinnedCertificate(sha256(signer.certificate())));
        assertEquals(Code.IDN_TEST_SAML_SIGNATURE_INVALID, r.failure());
    }

    @Test
    void aSignatureOverAnotherElementThanTheWholeDocumentIsRefused() throws Exception {
        byte[] wrapped = Meta.of().signed(signer, SignatureMethod.RSA_SHA256, DigestMethod.SHA256, "#inner");
        TestReport r = signIn().test(given(wrapped).withPinnedCertificate(sha256(signer.certificate())));
        assertEquals(Code.IDN_TEST_SAML_SIGNATURE_INVALID, r.failure());
    }

    @Test
    void aSignatureOverTheWholeDocumentByItsIdPasses() throws Exception {
        byte[] byId = Meta.of().signed(signer, SignatureMethod.RSA_SHA256, DigestMethod.SHA256, "#root");
        TestReport r = signIn().test(given(byId).withPinnedCertificate(sha256(signer.certificate())));
        assertTrue(r.passed(), r.message());
    }

    @Test
    void anRsaSha1SignatureIsRefusedEvenWithASha256Digest() throws Exception {
        byte[] m = Meta.of().signed(signer, SignatureMethod.RSA_SHA1, DigestMethod.SHA256, "");
        TestReport r = signIn().test(given(m).withPinnedCertificate(sha256(signer.certificate())));
        assertEquals(Code.IDN_TEST_SAML_SIGNATURE_INVALID, r.failure());
        assertTrue(refusedForSha1(r, "algorithm"), r.message());
    }

    @Test
    void aSha1DigestIsRefusedEvenUnderAnRsaSha256Signature() throws Exception {
        byte[] m = Meta.of().signed(signer, SignatureMethod.RSA_SHA256, DigestMethod.SHA1, "");
        TestReport r = signIn().test(given(m).withPinnedCertificate(sha256(signer.certificate())));
        assertEquals(Code.IDN_TEST_SAML_SIGNATURE_INVALID, r.failure());
        assertTrue(refusedForSha1(r, "digest"), r.message());
    }

    /**
     * SHA-1 is refused by the JDK's own secure validation policy when the signature is read (Java 21), or else by the
     * test sign-in's allow-list; either way never verified.
     */
    static boolean refusedForSha1(TestReport r, String allowListWord) {
        return r.message().contains("not readable") || r.message().contains(allowListWord);
    }

    @Test
    void anXPathTransformIsRefused() throws Exception {
        Meta meta = Meta.of();
        meta.xpath = true;
        TestReport r = signIn().test(given(meta.signed(signer)).withPinnedCertificate(sha256(signer.certificate())));
        assertEquals(Code.IDN_TEST_SAML_SIGNATURE_INVALID, r.failure());
        assertTrue(r.message().contains("transform"), r.message());
    }

    @Test
    void twoSignaturesAreRefused() throws Exception {
        Meta meta = Meta.of();
        meta.twice = true;
        TestReport r = signIn().test(given(meta.signed(signer)).withPinnedCertificate(sha256(signer.certificate())));
        assertEquals(Code.IDN_TEST_SAML_SIGNATURE_INVALID, r.failure());
        assertTrue(r.message().contains("more than one signature"), r.message());
    }

    // ---- The validity the metadata states ----

    @Test
    void metadataWhoseValidUntilHasPassedHasExpired() throws Exception {
        String past = Instant.now().minus(1, ChronoUnit.DAYS).toString();
        TestReport r = signIn().test(given(Meta.of().validUntil(past, null).bytes()));
        assertEquals(Code.IDN_TEST_SAML_METADATA_INVALID, r.failure());
        assertEquals("EXPIRED", r.reason());
        TestReport inner = signIn().test(given(Meta.of().validUntil(null, past).bytes()));
        assertEquals("EXPIRED", inner.reason(), "on the IDPSSODescriptor too");
        TestReport signed = signIn().test(given(Meta.of().validUntil(past, null).signed(signer))
                .withPinnedCertificate(sha256(signer.certificate())));
        assertEquals("EXPIRED", signed.reason(), "a signature does not make expired metadata current");
    }

    @Test
    void aValidUntilStillAheadOrAbsentPasses() {
        String ahead = Instant.now().plus(30, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS).toString();
        assertTrue(signIn().test(given(Meta.of().validUntil(ahead, ahead).bytes())).passed());
        String noOffset = ahead.substring(0, ahead.length() - 1);
        assertTrue(signIn().test(given(Meta.of().validUntil(noOffset, null).bytes())).passed(), "read as UTC");
        assertTrue(signIn().test(given(Meta.of().bytes())).passed(), "absent");
    }

    @Test
    void aValidUntilThatIsNotADateIsInvalid() {
        TestReport r = signIn().test(given(Meta.of().validUntil("next year", null).bytes()));
        assertEquals(Code.IDN_TEST_SAML_METADATA_INVALID, r.failure());
        assertEquals("VALID_UNTIL_UNREADABLE", r.reason());
        assertFalse(r.message().contains("next year"), r.message());
    }

    // ---- What a report never holds ----

    @Test
    void aReportNamesTheCheckNeverTheCertificateOrTheAddresses() throws Exception {
        List<TestReport> reports = List.of(
                signIn().test(given(Meta.of().signed(signer))),
                signIn().test(given(Meta.of().certificates(expired).bytes())),
                signIn().test(given(Meta.of().sso("http://idp.customer.example/sso").bytes())),
                signIn().test(given(Meta.of().entityId("https://other.example/saml").bytes())));
        for (TestReport r : reports) {
            assertFalse(r.message().contains("CN="), r.message());
            assertFalse(r.message().contains("idp.customer.example/sso"), r.message());
            assertFalse(r.message().contains("other.example"), r.message());
            assertFalse(r.message().contains(Base64.getEncoder().encodeToString(signer.certificate().getEncoded())
                    .substring(0, 40)), r.message());
        }
    }

    @Test
    void aTargetChecksItsSettings() {
        assertThrows(IllegalArgumentException.class, () -> SamlTarget.given(new byte[1], " ", GROUPS));
        assertThrows(IllegalArgumentException.class, () -> SamlTarget.given(new byte[1], ENTITY, ""));
        assertThrows(IllegalArgumentException.class, () -> given(new byte[1]).withPinnedCertificate("abc"));
        assertFalse(given("secret-ish".getBytes(StandardCharsets.UTF_8)).toString().contains("secret-ish"));
    }

    // ---- Made-up metadata ----

    /** One IdP's metadata, built as text; {@link #signed} signs it with the JDK's XML signature. */
    static final class Meta {
        String entityId = ENTITY;
        List<Credential> certs = new ArrayList<>(List.of(idp));
        String sso = SSO;
        List<String> attributes = List.of();
        String rootValidUntil;
        String idpValidUntil;
        boolean xpath;
        boolean twice;

        static Meta of() {
            return new Meta();
        }

        Meta entityId(String v) {
            entityId = v;
            return this;
        }

        Meta certificates(Credential... c) {
            certs = List.of(c);
            return this;
        }

        Meta sso(String v) {
            sso = v;
            return this;
        }

        Meta validUntil(String onRoot, String onIdp) {
            rootValidUntil = onRoot;
            idpValidUntil = onIdp;
            return this;
        }

        Meta attributes(String... names) {
            attributes = List.of(names);
            return this;
        }

        String text() {
            StringBuilder s = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
                    .append("<md:EntityDescriptor xmlns:md=\"").append(MD).append("\" xmlns:saml=\"").append(SAML)
                    .append("\" xmlns:ds=\"http://www.w3.org/2000/09/xmldsig#\" ID=\"root\" entityID=\"")
                    .append(entityId).append("\"")
                    .append(rootValidUntil == null ? "" : " validUntil=\"" + rootValidUntil + "\"").append(">")
                    .append("<md:IDPSSODescriptor ID=\"inner\"")
                    .append(idpValidUntil == null ? "" : " validUntil=\"" + idpValidUntil + "\"")
                    .append(" protocolSupportEnumeration=\"urn:oasis:names:tc:SAML:2.0:protocol\">");
            for (Credential c : certs) {
                s.append("<md:KeyDescriptor use=\"signing\"><ds:KeyInfo><ds:X509Data><ds:X509Certificate>")
                        .append(Base64.getEncoder().encodeToString(der(c.certificate())))
                        .append("</ds:X509Certificate></ds:X509Data></ds:KeyInfo></md:KeyDescriptor>");
            }
            if (sso != null) {
                s.append("<md:SingleSignOnService Binding=\"urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect\" ")
                        .append("Location=\"").append(sso).append("\"/>");
            }
            for (String a : attributes) {
                s.append("<saml:Attribute Name=\"").append(a).append("\"/>");
            }
            return s.append("</md:IDPSSODescriptor></md:EntityDescriptor>").toString();
        }

        byte[] bytes() {
            return text().getBytes(StandardCharsets.UTF_8);
        }

        byte[] signed(Credential by) throws Exception {
            return signed(by, SignatureMethod.RSA_SHA256, DigestMethod.SHA256, "");
        }

        byte[] signed(Credential by, String signatureMethod, String digestMethod, String referenceUri)
                throws Exception {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            Document doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(bytes()));
            sign(doc, by, signatureMethod, digestMethod, referenceUri);
            if (twice) sign(doc, by, signatureMethod, digestMethod, referenceUri);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            TransformerFactory.newInstance().newTransformer().transform(new DOMSource(doc), new StreamResult(out));
            return out.toByteArray();
        }

        private void sign(Document doc, Credential by, String signatureMethod, String digestMethod,
                          String referenceUri) throws Exception {
            Element root = doc.getDocumentElement();
            root.setIdAttribute("ID", true);
            ((Element) root.getElementsByTagNameNS(MD, "IDPSSODescriptor").item(0)).setIdAttribute("ID", true);
            XMLSignatureFactory x = XMLSignatureFactory.getInstance("DOM");
            List<Transform> transforms = new ArrayList<>(List.of(
                    x.newTransform(Transform.ENVELOPED, (TransformParameterSpec) null),
                    x.newTransform(CanonicalizationMethod.EXCLUSIVE, (TransformParameterSpec) null)));
            if (xpath) {
                transforms.add(1, x.newTransform(Transform.XPATH, new XPathFilterParameterSpec(
                        "not(ancestor-or-self::ds:Signature)", Map.of("ds", XMLSignature.XMLNS))));
            }
            Reference ref = x.newReference(referenceUri, x.newDigestMethod(digestMethod, null), transforms,
                    null, null);
            SignedInfo si = x.newSignedInfo(x.newCanonicalizationMethod(CanonicalizationMethod.EXCLUSIVE,
                    (C14NMethodParameterSpec) null), x.newSignatureMethod(signatureMethod, null), List.of(ref));
            KeyInfoFactory kif = x.getKeyInfoFactory();
            X509Data data = kif.newX509Data(List.of(by.certificate()));
            KeyInfo ki = kif.newKeyInfo(List.of(data));
            DOMSignContext ctx = new DOMSignContext(by.key(), root, root.getFirstChild());
            ctx.setDefaultNamespacePrefix("ds");
            XMLSignature sig = x.newXMLSignature(si, ki);
            sig.sign(ctx);
        }
    }

    // ---- Certificates ----

    record Credential(X509Certificate certificate, PrivateKey key) {
    }

    static byte[] der(X509Certificate c) {
        try {
            return c.getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha256(X509Certificate c) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(c.getEncoded()));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** A throwaway RSA certificate from keytool, starting {@code startDays} from today, valid {@code validDays}. */
    static Credential make(String name, int startDays, int validDays) throws Exception {
        Path store = dir.resolve(name + ".p12");
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process p = new ProcessBuilder(List.of(keytool, "-genkeypair", "-alias", name, "-keyalg", "RSA", "-keysize",
                "2048", "-dname", "CN=made-up " + name, "-startdate", (startDays >= 0 ? "+" : "") + startDays + "d",
                "-validity", Integer.toString(validDays), "-storetype", "PKCS12", "-keystore", store.toString(),
                "-storepass", "changeit", "-keypass", "changeit")).redirectErrorStream(true).start();
        byte[] output = p.getInputStream().readAllBytes();
        if (!p.waitFor(60, TimeUnit.SECONDS) || p.exitValue() != 0) {
            throw new IOException("keytool failed: " + new String(output));
        }
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(store)) {
            ks.load(in, "changeit".toCharArray());
        }
        return new Credential((X509Certificate) ks.getCertificate(name),
                (PrivateKey) ks.getKey(name, "changeit".toCharArray()));
    }
}
