package com.documentplatform.identity.signin;

import com.documentplatform.identity.signin.TestReport.Code;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import javax.xml.XMLConstants;
import javax.xml.crypto.MarshalException;
import javax.xml.crypto.dsig.CanonicalizationMethod;
import javax.xml.crypto.dsig.DigestMethod;
import javax.xml.crypto.dsig.Reference;
import javax.xml.crypto.dsig.SignatureMethod;
import javax.xml.crypto.dsig.Transform;
import javax.xml.crypto.dsig.XMLSignature;
import javax.xml.crypto.dsig.XMLSignatureException;
import javax.xml.crypto.dsig.XMLSignatureFactory;
import javax.xml.crypto.dsig.dom.DOMValidateContext;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The test sign-in of a SAML login connection: before a draft is used, the IT Admin proves that the login system's
 * metadata is readable and fits the connection. The checks, in order; the first failure ends the test with its own
 * {@link Code}:
 * <ol>
 *   <li>The metadata: from its address through the {@link IssuerFetch} (https; http only on this machine for an
 *       allowed local test issuer), at most {@link #MAX_METADATA_BYTES}, parsed with no document type, no entities
 *       and nothing fetched from inside it.</li>
 *   <li>One {@code EntityDescriptor} with one {@code IDPSSODescriptor}, whose {@code entityID} is exactly the
 *       expected one; a {@code validUntil} on either of them still in the future (none is a pass).</li>
 *   <li>A signing certificate, at least one of them within its dates (a rollover lists two).</li>
 *   <li>When the metadata is signed, or a certificate is pinned: one signature over the whole document (no other
 *       element, no other address), SHA-256 or stronger, verifying with the pinned certificate; without a pin it is
 *       only checked against the certificate it carries, and the report says so ({@code SIGNED_BY_ITSELF}).</li>
 *   <li>A single sign-on address with the HTTP-POST or HTTP-Redirect binding on https (http on this machine only
 *       for a local test issuer).</li>
 *   <li>The groups attribute offered by the metadata; when it is not listed the test still passes, with the note
 *       {@code GROUPS_ATTRIBUTE_NOT_LISTED} (many login systems send attributes they do not list).</li>
 * </ol>
 * Nothing is stored. Reports name the check, never an entity ID, address, certificate or attribute value.
 */
public final class SamlTestSignIn {

    public static final int MAX_METADATA_BYTES = 1024 * 1024;

    static final String MD = "urn:oasis:names:tc:SAML:2.0:metadata";
    static final String SAML = "urn:oasis:names:tc:SAML:2.0:assertion";
    static final String DSIG = XMLSignature.XMLNS;
    static final Set<String> BINDINGS = Set.of("urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST",
            "urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect");
    static final Set<String> SIGNATURE_METHODS = Set.of(SignatureMethod.RSA_SHA256, SignatureMethod.RSA_SHA384,
            SignatureMethod.RSA_SHA512, SignatureMethod.ECDSA_SHA256, SignatureMethod.ECDSA_SHA384,
            SignatureMethod.ECDSA_SHA512, SignatureMethod.RSA_PSS);
    static final Set<String> DIGEST_METHODS = Set.of(DigestMethod.SHA256, DigestMethod.SHA384, DigestMethod.SHA512);
    static final Set<String> TRANSFORMS = Set.of(Transform.ENVELOPED, CanonicalizationMethod.EXCLUSIVE,
            CanonicalizationMethod.EXCLUSIVE_WITH_COMMENTS, CanonicalizationMethod.INCLUSIVE,
            CanonicalizationMethod.INCLUSIVE_WITH_COMMENTS);

    /** The note when the metadata is not signed. */
    public static final String UNSIGNED = "UNSIGNED";
    /** The note when the signature verifies only with the certificate it carries itself. */
    public static final String SIGNED_BY_ITSELF = "SIGNED_BY_ITSELF";
    /** The note when the metadata does not list the groups attribute. */
    public static final String GROUPS_ATTRIBUTE_NOT_LISTED = "GROUPS_ATTRIBUTE_NOT_LISTED";

    private final IssuerFetch fetch;
    private final Clock clock;

    public SamlTestSignIn(IssuerFetch fetch, Clock clock) {
        this.fetch = Objects.requireNonNull(fetch, "fetch");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Runs the test; an http metadata address is refused. */
    public TestReport test(SamlTarget target) {
        return test(target, false);
    }

    /**
     * Runs the test.
     *
     * @param localTestIssuer the login system is an allowed local test issuer (http on this machine under a
     *                        development licence; the caller checked {@link LocalTestIssuers})
     */
    public TestReport test(SamlTarget target, boolean localTestIssuer) {
        Objects.requireNonNull(target, "target");

        // 1. The metadata.
        byte[] bytes = target.metadataBytes();
        if (bytes == null) {
            URI address = target.address().orElseThrow();
            boolean local = LocalTestIssuers.isLocalHttp(address);
            if (!address.isAbsolute() || address.getHost() == null
                    || !("https".equals(address.getScheme()) || (localTestIssuer && local))) {
                return fail(Code.IDN_TEST_SAML_METADATA_UNREACHABLE, "The metadata address is not an https address.",
                        "HTTP_NOT_ALLOWED");
            }
            IssuerFetch.Response answer;
            try {
                answer = fetch.get(address, MAX_METADATA_BYTES, localTestIssuer && local);
            } catch (IssuerFetch.Refused e) {
                return fail(Code.IDN_TEST_SAML_METADATA_UNREACHABLE, "The metadata could not be fetched ("
                        + e.reason() + "). Check the metadata address, and that this server may reach it.",
                        e.reason());
            } catch (IOException | RuntimeException e) {
                return fail(Code.IDN_TEST_SAML_METADATA_UNREACHABLE, "The metadata could not be fetched. Check the "
                        + "metadata address, and that this server may reach it.", "FETCH_FAILED");
            }
            if (answer.status() != 200) {
                return fail(Code.IDN_TEST_SAML_METADATA_UNREACHABLE, "The login system answered " + answer.status()
                        + " for its metadata. Check the metadata address.", "HTTP_" + answer.status());
            }
            bytes = answer.body();
        }
        if (bytes.length > MAX_METADATA_BYTES) {
            return fail(Code.IDN_TEST_SAML_METADATA_INVALID, "The metadata is larger than "
                    + (MAX_METADATA_BYTES / 1024) + " KiB. Use the metadata of this one login system, not a "
                    + "federation's list.", "TOO_LARGE");
        }
        Document doc;
        try {
            doc = parse(bytes);
        } catch (SAXException | IOException | ParserConfigurationException | RuntimeException e) {
            return fail(Code.IDN_TEST_SAML_METADATA_INVALID, "The metadata is not readable XML, or it has a document "
                    + "type or entities (refused).", null);
        }

        // 2. One entity, one login system in it, the expected entity ID.
        Element root = doc.getDocumentElement();
        if (!MD.equals(root.getNamespaceURI()) || !"EntityDescriptor".equals(root.getLocalName())) {
            return fail(Code.IDN_TEST_SAML_METADATA_INVALID, "The metadata is not one SAML EntityDescriptor.", null);
        }
        List<Element> idps = children(root, MD, "IDPSSODescriptor");
        if (idps.size() != 1) {
            return fail(Code.IDN_TEST_SAML_METADATA_INVALID, "The metadata does not describe exactly one login "
                    + "system (IDPSSODescriptor): it has " + idps.size() + ".", null);
        }
        Element idp = idps.getFirst();
        if (!target.entityId().equals(root.getAttribute("entityID"))) {
            return fail(Code.IDN_TEST_SAML_ENTITY_ID_MISMATCH, "The metadata names another entity ID than the "
                    + "connection's. Copy the entity ID exactly as the login system shows it.", null);
        }

        Instant now = clock.instant();
        for (Element described : List.of(root, idp)) {
            String validUntil = described.getAttribute("validUntil");
            if (validUntil.isEmpty()) continue;
            Instant until;
            try {
                until = dateTime(validUntil.strip());
            } catch (DateTimeException e) {
                return fail(Code.IDN_TEST_SAML_METADATA_INVALID, "The metadata's validUntil is not a date and time.",
                        "VALID_UNTIL_UNREADABLE");
            }
            if (!until.isAfter(now)) {
                return fail(Code.IDN_TEST_SAML_METADATA_INVALID, "The metadata has expired: its validUntil has "
                        + "passed. Get the login system's current metadata.", "EXPIRED");
            }
        }

        // 3. Signing certificates.
        List<X509Certificate> signing = new ArrayList<>();
        try {
            for (Element kd : children(idp, MD, "KeyDescriptor")) {
                String use = kd.getAttribute("use");
                if (!use.isEmpty() && !"signing".equals(use)) continue;
                signing.addAll(certificates(kd));
            }
        } catch (CertificateException | RuntimeException e) {
            return fail(Code.IDN_TEST_SAML_METADATA_INVALID, "A signing certificate in the metadata is not readable.",
                    null);
        }
        if (signing.isEmpty()) {
            return fail(Code.IDN_TEST_SAML_METADATA_INVALID, "The metadata lists no signing certificate.", null);
        }
        Date today = Date.from(now);
        long current = signing.stream().filter(c -> within(c, today)).count();
        if (current == 0) {
            return fail(Code.IDN_TEST_SAML_CERTIFICATE_EXPIRED, "None of the metadata's " + signing.size()
                    + " signing certificate(s) is within its dates. Get the login system's current metadata, or "
                    + "renew its signing certificate.", null);
        }

        // 4. The signature.
        String note;
        List<Element> signatures = children(root, DSIG, "Signature");
        if (signatures.isEmpty()) {
            if (target.pinnedCertificate().isPresent()) {
                return fail(Code.IDN_TEST_SAML_SIGNATURE_INVALID, "A certificate is pinned, but the metadata is not "
                        + "signed.", null);
            }
            note = UNSIGNED;
        } else if (signatures.size() > 1) {
            return fail(Code.IDN_TEST_SAML_SIGNATURE_INVALID, "The metadata has more than one signature.", null);
        } else {
            String problem = verify(root, signatures.getFirst(), target.pinBytes(), signing);
            if (problem != null) return fail(Code.IDN_TEST_SAML_SIGNATURE_INVALID, problem, null);
            note = target.pinnedCertificate().isPresent() ? null : SIGNED_BY_ITSELF;
        }

        // 5. The single sign-on address.
        int offered = 0;
        boolean usable = false;
        for (Element sso : children(idp, MD, "SingleSignOnService")) {
            if (!BINDINGS.contains(sso.getAttribute("Binding"))) continue;
            offered++;
            URI location;
            try {
                location = new URI(sso.getAttribute("Location"));
            } catch (Exception e) {
                continue;
            }
            if (location.isAbsolute() && location.getHost() != null && ("https".equals(location.getScheme())
                    || (localTestIssuer && LocalTestIssuers.isLocalHttp(location)))) {
                usable = true;
            }
        }
        if (offered == 0) {
            return fail(Code.IDN_TEST_SAML_METADATA_INVALID, "The metadata has no single sign-on address with the "
                    + "HTTP-POST or HTTP-Redirect binding.", null);
        }
        if (!usable) {
            return fail(Code.IDN_TEST_SAML_SSO_NOT_HTTPS, "The login system's single sign-on address is not an "
                    + "https address.", null);
        }

        // 6. The groups attribute.
        boolean listed = false;
        for (Element a : children(idp, SAML, "Attribute")) {
            if (target.groupsAttribute().equals(a.getAttribute("Name"))
                    || target.groupsAttribute().equals(a.getAttribute("FriendlyName"))) {
                listed = true;
            }
        }
        if (note == null && !listed) note = GROUPS_ATTRIBUTE_NOT_LISTED;

        String message = "The metadata fits the connection: entity ID, " + current + " current signing "
                + "certificate(s), " + switch (note == null ? "" : note) {
                    case UNSIGNED -> "not signed (no certificate pinned), ";
                    case SIGNED_BY_ITSELF -> "signed, checked only against its own certificate (pin the signing "
                            + "certificate to check who signed it), ";
                    default -> signatures.isEmpty() ? "" : "signed by the pinned certificate, ";
                } + "an https single sign-on address" + (listed ? ", and the groups attribute is listed."
                : "; the groups attribute is not listed (a test sign-in of a person shows whether it is sent).");
        return new TestReport(null, message, note, false);
    }

    /** An xs:dateTime: with its offset, or UTC when it has none (SAML writes its times in UTC). */
    static Instant dateTime(String value) {
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeException withoutOffset) {
            return LocalDateTime.parse(value).toInstant(ZoneOffset.UTC);
        }
    }

    private static TestReport fail(Code code, String message, String reason) {
        return TestReport.fail(code, message, reason, false);
    }

    /** The problem with the signature, or null when it verifies. */
    private static String verify(Element root, Element signature, byte[] pin, List<X509Certificate> signing) {
        XMLSignatureFactory factory = XMLSignatureFactory.getInstance("DOM");
        if (root.hasAttribute("ID")) root.setIdAttribute("ID", true);
        DOMValidateContext probe = new DOMValidateContext(new NoKey(), signature);
        XMLSignature sig;
        try {
            sig = factory.unmarshalXMLSignature(probe);
        } catch (MarshalException | RuntimeException e) {
            return "The metadata's signature is not readable.";
        }
        if (!SIGNATURE_METHODS.contains(sig.getSignedInfo().getSignatureMethod().getAlgorithm())) {
            return "The metadata's signature uses an algorithm that is not accepted (SHA-256 or stronger).";
        }
        List<?> refs = sig.getSignedInfo().getReferences();
        if (refs.size() != 1) return "The metadata's signature does not cover exactly the whole document.";
        Reference ref = (Reference) refs.getFirst();
        String uri = ref.getURI();
        String rootId = root.getAttribute("ID");
        if (!(uri == null || uri.isEmpty() || (!rootId.isEmpty() && uri.equals("#" + rootId)))) {
            return "The metadata's signature does not cover the whole document.";
        }
        if (!DIGEST_METHODS.contains(ref.getDigestMethod().getAlgorithm())) {
            return "The metadata's signature uses a digest that is not accepted (SHA-256 or stronger).";
        }
        for (Object t : ref.getTransforms()) {
            if (!TRANSFORMS.contains(((Transform) t).getAlgorithm())) {
                return "The metadata's signature uses a transform that is not accepted.";
            }
        }

        List<X509Certificate> candidates = new ArrayList<>();
        try {
            for (Element ki : children(signature, DSIG, "KeyInfo")) candidates.addAll(certificates(ki));
        } catch (CertificateException | RuntimeException e) {
            return "The certificate in the metadata's signature is not readable.";
        }
        candidates.addAll(signing);
        X509Certificate key = null;
        for (X509Certificate c : candidates) {
            if (pin == null || MessageDigest.isEqual(pin, sha256(c))) {
                key = c;
                break;
            }
        }
        if (key == null) {
            return pin == null ? "The metadata's signature names no certificate."
                    : "The metadata is not signed by the pinned certificate.";
        }
        DOMValidateContext ctx = new DOMValidateContext(key.getPublicKey(), signature);
        ctx.setProperty("org.jcp.xml.dsig.secureValidation", Boolean.TRUE);
        if (!rootId.isEmpty()) ctx.setIdAttributeNS(root, null, "ID");
        try {
            XMLSignature checked = factory.unmarshalXMLSignature(ctx);
            if (!checked.validate(ctx)) {
                return pin == null ? "The metadata's signature does not verify: it was changed after signing."
                        : "The metadata's signature does not verify with the pinned certificate: it was changed "
                        + "after signing, or signed by another certificate.";
            }
        } catch (MarshalException | XMLSignatureException | RuntimeException e) {
            return "The metadata's signature could not be checked.";
        }
        return null;
    }

    private static byte[] sha256(X509Certificate c) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(c.getEncoded());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean within(X509Certificate c, Date now) {
        return !now.before(c.getNotBefore()) && !now.after(c.getNotAfter());
    }

    /** The certificates of every X509Data/X509Certificate under the element. */
    private static List<X509Certificate> certificates(Element parent) throws CertificateException {
        List<X509Certificate> out = new ArrayList<>();
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        var nodes = parent.getElementsByTagNameNS(DSIG, "X509Certificate");
        for (int i = 0; i < nodes.getLength(); i++) {
            String text = nodes.item(i).getTextContent().replaceAll("\\s", "");
            out.add((X509Certificate) cf.generateCertificate(new ByteArrayInputStream(
                    Base64.getDecoder().decode(text))));
        }
        return out;
    }

    private static List<Element> children(Element parent, String ns, String name) {
        List<Element> out = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && ns.equals(e.getNamespaceURI()) && name.equals(e.getLocalName())) out.add(e);
        }
        return out;
    }

    /** Parses with no document type, no entities, no XInclude and nothing fetched; errors are never printed. */
    static Document parse(byte[] bytes) throws ParserConfigurationException, SAXException, IOException {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature("http://xml.org/sax/features/external-general-entities", false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        DocumentBuilder b = f.newDocumentBuilder();
        b.setErrorHandler(new ErrorHandler() {
            @Override
            public void warning(SAXParseException e) {
            }

            @Override
            public void error(SAXParseException e) throws SAXException {
                throw e;
            }

            @Override
            public void fatalError(SAXParseException e) throws SAXException {
                throw e;
            }
        });
        b.setEntityResolver((publicId, systemId) -> {
            throw new SAXException("No entity is fetched.");
        });
        return b.parse(new ByteArrayInputStream(bytes));
    }

    /** A key selector placeholder to read the signature's parts before choosing its key. */
    private record NoKey() implements java.security.Key {
        @Override
        public String getAlgorithm() {
            return "none";
        }

        @Override
        public String getFormat() {
            return null;
        }

        @Override
        public byte[] getEncoded() {
            return null;
        }
    }
}
