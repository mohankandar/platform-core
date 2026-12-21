package com.documentplatform.identity.signin;

import java.net.URI;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * What a SAML test sign-in checks: the login system's metadata, from its address or as the file IT was given, the
 * entity ID the connection expects, the attribute that carries the person's groups, and optionally the SHA-256 of the
 * certificate that must have signed the metadata.
 */
public final class SamlTarget {

    private final URI address;
    private final byte[] metadata;
    private final String entityId;
    private final String groupsAttribute;
    private final String pinnedCertificate;

    private SamlTarget(URI address, byte[] metadata, String entityId, String groupsAttribute, String pin) {
        this.address = address;
        this.metadata = metadata;
        this.entityId = required(entityId, "entityId");
        this.groupsAttribute = required(groupsAttribute, "groupsAttribute");
        this.pinnedCertificate = pin;
    }

    /** Metadata read from its address (https; http only for a local test issuer on this machine). */
    public static SamlTarget fetched(URI address, String entityId, String groupsAttribute) {
        Objects.requireNonNull(address, "address");
        return new SamlTarget(address, null, entityId, groupsAttribute, null);
    }

    /** Metadata IT was given as a file. */
    public static SamlTarget given(byte[] metadata, String entityId, String groupsAttribute) {
        Objects.requireNonNull(metadata, "metadata");
        return new SamlTarget(null, metadata.clone(), entityId, groupsAttribute, null);
    }

    /**
     * The same target with the SHA-256 of the certificate that must have signed the metadata: 64 hex digits, colons
     * and upper case allowed.
     */
    public SamlTarget withPinnedCertificate(String sha256) {
        Objects.requireNonNull(sha256, "sha256");
        String hex = sha256.replace(":", "").strip().toLowerCase(Locale.ROOT);
        if (hex.length() != 64 || !hex.chars().allMatch(c -> Character.digit(c, 16) >= 0)) {
            throw new IllegalArgumentException("A pinned certificate is its SHA-256: 64 hex digits.");
        }
        return new SamlTarget(address, metadata, entityId, groupsAttribute, hex);
    }

    public Optional<URI> address() {
        return Optional.ofNullable(address);
    }

    /** The metadata IT gave, a copy; empty when it is fetched from {@link #address()}. */
    public Optional<byte[]> metadata() {
        return Optional.ofNullable(metadata).map(byte[]::clone);
    }

    byte[] metadataBytes() {
        return metadata;
    }

    public String entityId() {
        return entityId;
    }

    public String groupsAttribute() {
        return groupsAttribute;
    }

    /** The pinned certificate's SHA-256 in lower-case hex, without colons. */
    public Optional<String> pinnedCertificate() {
        return Optional.ofNullable(pinnedCertificate);
    }

    byte[] pinBytes() {
        return pinnedCertificate == null ? null : HexFormat.of().parseHex(pinnedCertificate);
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " is empty.");
        return value;
    }

    @Override
    public String toString() {
        return "SamlTarget[" + (address != null ? "fetched" : "given, " + metadata.length + " bytes")
                + (pinnedCertificate != null ? ", pinned" : "") + "]";
    }
}
