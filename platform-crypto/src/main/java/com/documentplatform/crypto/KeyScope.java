package com.documentplatform.crypto;

import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which wrapping key protects data: the customer's own, or the key of one of the customer's entities.
 *
 * <p>A data key wrapped by an entity's key is stored with the entity in front of the key service's text,
 * {@code en1.<32 hex entity>.<wrapped>}; a data key wrapped by the customer's key is stored as before, without it. The
 * entity is not secret and is not authenticated: changing it does not help, because only the entity's own key opens
 * what it wrapped. It lets a wrong entity be refused before any key is used ({@link CryptoError#CRYPTO_WRONG_ENTITY}).
 */
public final class KeyScope {

    static final String ENTITY_TAG = "en1.";
    private static final Pattern TAGGED = Pattern.compile("en1\\.([0-9a-f]{32})\\.(.+)", Pattern.DOTALL);

    private final CustomerId customer;
    private final UUID entity;

    private KeyScope(CustomerId customer, UUID entity) {
        this.customer = Objects.requireNonNull(customer, "customer");
        this.entity = entity;
    }

    /** The customer's own wrapping key, as in every release before entity keys. */
    public static KeyScope customer(CustomerId customer) {
        return new KeyScope(customer, null);
    }

    /** The wrapping key of one entity of the customer. */
    public static KeyScope entity(CustomerId customer, UUID entity) {
        return new KeyScope(customer, Objects.requireNonNull(entity, "entity"));
    }

    /**
     * The key that wrapped {@code wrapped}, read from its text (calls nothing): the entity named in front of it, else
     * the customer's key.
     */
    public static KeyScope of(CustomerId customer, String wrapped) {
        Matcher m = tagged(wrapped);
        return m == null ? customer(customer) : entity(customer, uuid(m.group(1)));
    }

    public CustomerId customer() {
        return customer;
    }

    /** The entity, or empty for the customer's own key. */
    public Optional<UUID> entity() {
        return Optional.ofNullable(entity);
    }

    public boolean isEntity() {
        return entity != null;
    }

    /** The entity as 32 lowercase hex digits; only for an entity scope. */
    public String entityHex() {
        if (entity == null) {
            throw new IllegalStateException("The customer's scope has no entity");
        }
        return entity.toString().replace("-", "");
    }

    // ---- the stored form, for KeyService ----

    /** {@code inner} with this scope's entity in front; unchanged for the customer's scope. */
    String tag(String inner) {
        return entity == null ? inner : ENTITY_TAG + entityHex() + "." + inner;
    }

    /** The entity named in front of {@code wrapped}, or null. */
    static UUID entityOf(String wrapped) {
        Matcher m = tagged(wrapped);
        return m == null ? null : uuid(m.group(1));
    }

    /** The key service's own text, without the entity in front. */
    static String untagged(String wrapped) {
        Matcher m = tagged(wrapped);
        return m == null ? wrapped : m.group(2);
    }

    private static Matcher tagged(String wrapped) {
        if (wrapped == null || !wrapped.startsWith(ENTITY_TAG)) {
            return null;
        }
        Matcher m = TAGGED.matcher(wrapped);
        return m.matches() ? m : null;
    }

    private static UUID uuid(String hex) {
        byte[] b = HexFormat.of().parseHex(hex);
        long hi = 0;
        long lo = 0;
        for (int i = 0; i < 8; i++) {
            hi = (hi << 8) | (b[i] & 0xff);
            lo = (lo << 8) | (b[i + 8] & 0xff);
        }
        return new UUID(hi, lo);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof KeyScope k && customer.equals(k.customer) && Objects.equals(entity, k.entity);
    }

    @Override
    public int hashCode() {
        return Objects.hash(customer, entity);
    }

    @Override
    public String toString() {
        return entity == null ? "KeyScope[customer " + customer + "]"
                : "KeyScope[customer " + customer + ", entity " + entity + "]";
    }
}
