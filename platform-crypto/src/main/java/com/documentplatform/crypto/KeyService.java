package com.documentplatform.crypto;

import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * The plug-in point for the service that holds the customers' keys. Each customer has two keys of its own in it:
 * a <b>wrapping key</b> that protects data keys, and a <b>fingerprint key</b> for keyed fingerprints. Neither ever
 * leaves the key service: data keys are wrapped and unwrapped there, fingerprints are computed there.
 *
 * <p>Implementations: {@code vault.VaultKeyService} (HashiCorp Vault Transit). Later: AWS KMS and Azure Key Vault
 * (see {@code docs/design/crypto.md} for how their calls map). Tests: the in-memory key service of
 * {@code platform-crypto-testkit}.
 *
 * <p>Every method throws {@link CryptoException} with a specific {@link CryptoError}; nothing it throws or logs holds
 * a key, a token or a value. Implementations are thread-safe.
 */
public interface KeyService {

    /** The most items one {@link #unwrapAll} takes. */
    int MAX_BATCH = 100;

    /** A short, stable name of the kind of key service, written into every envelope (for example "vault-transit"). */
    String id();

    /**
     * Creates the customer's wrapping key and fingerprint key if they do not exist yet; does nothing if they do.
     * This is the set-up step's job: at runtime the app's credentials normally may not create keys.
     */
    void createKeys(CustomerId customer);

    /** The versions of the customer's wrapping key. {@link CryptoError#CRYPTO_KEY_MISSING} if it does not exist. */
    KeyVersions wrappingKey(CustomerId customer);

    /** The versions of the customer's fingerprint key. */
    KeyVersions fingerprintKey(CustomerId customer);

    /** A new random 256-bit data key, and the same key wrapped by the latest version of the wrapping key. */
    DataKey newDataKey(CustomerId customer);

    /**
     * The data key inside {@code wrapped}. Works for every version of the wrapping key that is still usable;
     * {@link CryptoError#CRYPTO_KEY_DISABLED} for a version below the lowest usable one,
     * {@link CryptoError#CRYPTO_CIPHERTEXT_INVALID} if it was changed or wrapped for another customer. The caller wipes
     * the array after use.
     */
    byte[] unwrap(CustomerId customer, String wrapped);

    /**
     * The data keys inside many wrapped ones of one customer: one result per item, in the order given, in as few calls
     * as the key service allows (Vault Transit: one call with a batch). The default makes one call per item.
     *
     * <p>An item that was changed or wrapped for another customer ({@link CryptoError#CRYPTO_CIPHERTEXT_INVALID}), or
     * whose key version is switched off ({@link CryptoError#CRYPTO_KEY_DISABLED}), fails as that item; the others
     * still open. Every other failure (key service away, login or permission refused, key missing, an answer that is
     * not one result per item) throws as {@link #unwrap} does, and nothing is returned. An empty list calls nothing.
     * The caller wipes the results ({@link Unwrapped#closeAll}).
     *
     * @throws IllegalArgumentException more than {@link #MAX_BATCH} items; nothing was called
     * @throws NullPointerException     a null item; nothing was called
     */
    default java.util.List<Unwrapped> unwrapAll(CustomerId customer, java.util.List<String> wrapped) {
        Objects.requireNonNull(customer, "customer");
        java.util.List<String> items = java.util.List.copyOf(wrapped);
        if (items.size() > MAX_BATCH) {
            throw new IllegalArgumentException("A batch has at most " + MAX_BATCH + " items");
        }
        java.util.List<Unwrapped> out = new java.util.ArrayList<>(items.size());
        boolean done = false;
        try {
            for (String item : items) {
                try {
                    out.add(Unwrapped.opened(unwrap(customer, item)));
                } catch (CryptoException e) {
                    if (!Unwrapped.isItemError(e.code())) {
                        throw e;
                    }
                    out.add(Unwrapped.failed(e));
                }
            }
            done = true;
            return java.util.List.copyOf(out);
        } finally {
            if (!done) {
                Unwrapped.closeAll(out);
            }
        }
    }

    /** {@code wrapped} wrapped again by the latest version of the wrapping key, without the data key leaving. */
    String rewrap(CustomerId customer, String wrapped);

    /** The version of the wrapping key {@code wrapped} was made with. Reads only the reference, calls nothing. */
    int versionOf(String wrapped);

    /** Adds a new version to the customer's wrapping key; older versions still unwrap. Returns the new version. */
    int rotate(CustomerId customer);

    /** HMAC-SHA256 of {@code input} with the given version of the customer's fingerprint key (32 bytes). */
    byte[] fingerprint(CustomerId customer, int version, byte[] input);

    /**
     * HMAC-SHA256 of each input with the given version of the customer's fingerprint key, in the order given, in as
     * few calls as the key service allows (Vault Transit: one call with a batch). The default makes one call per
     * input.
     */
    default java.util.List<byte[]> fingerprints(CustomerId customer, int version, java.util.List<byte[]> inputs) {
        java.util.List<byte[]> out = new java.util.ArrayList<>(inputs.size());
        for (byte[] input : inputs) {
            out.add(fingerprint(customer, version, input));
        }
        return out;
    }

    /**
     * Destroys every key of the customer (its wrapping key, its fingerprint key and the wrapping key of each of its
     * entities), with every version: <b>irreversible</b>. Afterwards
     * nothing of that customer opens any more, anywhere, backups of the app's database included, and no fingerprint can
     * be computed ({@link CryptoError#CRYPTO_KEY_MISSING}). This is the customer-exit step behind the offboarding
     * certificate; only the {@code crypto destroy-customer-keys} command calls it, with the set-up and offboard login
     * (policies platform-crypto-setup and platform-crypto-offboard). The app's runtime policy cannot ({@link CryptoError#CRYPTO_PERMISSION_DENIED}, nothing destroyed).
     *
     * <p>A key that is already gone is reported {@link KeyDestruction.State#ABSENT}, so a rerun after a partial
     * failure finishes the job. The default refuses: a key service that cannot destroy keys says so.
     */
    default KeyDestruction destroyCustomerKeys(CustomerId customer) {
        throw new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR, "key service " + id()
                + " cannot destroy keys");
    }

    // ---- a wrapping key per entity ----

    /**
     * The key service's keys per entity, or empty when it has none. A key service that has them overrides this; the
     * calls below with a {@link KeyScope} use it for an entity's scope and, without it, refuse with
     * {@link CryptoError#CRYPTO_ENTITY_KEYS_UNSUPPORTED}: they never fall back to the customer's key.
     */
    default java.util.Optional<EntityKeys> entityKeys() {
        return java.util.Optional.empty();
    }

    /**
     * Creates the scope's wrapping key if it does not exist yet (for the customer's scope: {@link #createKeys}). The
     * set-up step's job.
     */
    default void createKeys(KeyScope scope) {
        if (scope.isEntity()) {
            requireEntityKeys(this).create(scope.customer(), scope.entity().orElseThrow());
        } else {
            createKeys(scope.customer());
        }
    }

    /** The versions of the scope's wrapping key. */
    default KeyVersions wrappingKey(KeyScope scope) {
        return scope.isEntity() ? requireEntityKeys(this).versions(scope.customer(), scope.entity().orElseThrow())
                : wrappingKey(scope.customer());
    }

    /**
     * A new data key wrapped by the scope's key. For an entity, the wrapped text names the entity in front
     * ({@link KeyScope}); store it as it is.
     */
    default DataKey newDataKey(KeyScope scope) {
        if (!scope.isEntity()) {
            return newDataKey(scope.customer());
        }
        DataKey dk = requireEntityKeys(this).newDataKey(scope.customer(), scope.entity().orElseThrow());
        return new DataKey(dk.key(), scope.tag(dk.wrapped()), dk.version());
    }

    /**
     * The data key inside {@code wrapped}, read for {@code scope}. Data of an entity opens only for that entity's
     * scope; data under the customer's key (not moved yet) opens for the customer's scope and for every entity's
     * scope of that customer. {@link CryptoError#CRYPTO_WRONG_ENTITY} before any call when it names another entity,
     * or an entity while the customer's scope was asked for.
     */
    default byte[] unwrap(KeyScope scope, String wrapped) {
        UUID entity = checkEntity(scope, wrapped);
        if (entity != null) {
            return requireEntityKeys(this).unwrap(scope.customer(), entity, KeyScope.untagged(wrapped));
        }
        if (scope.isEntity()) {
            requireEntityKeys(this);
        }
        return unwrap(scope.customer(), wrapped);
    }

    /**
     * {@link #unwrap(KeyScope, String)} for many items: one call per key among them (the scope's entity key and the
     * customer's key: at most two). An item of another entity fails as that item
     * ({@link CryptoError#CRYPTO_WRONG_ENTITY}); the rest is as {@link #unwrapAll(CustomerId, java.util.List)}.
     */
    default java.util.List<Unwrapped> unwrapAll(KeyScope scope, java.util.List<String> wrapped) {
        Objects.requireNonNull(scope, "scope");
        java.util.List<String> items = java.util.List.copyOf(wrapped);
        if (items.size() > MAX_BATCH) {
            throw new IllegalArgumentException("A batch has at most " + MAX_BATCH + " items");
        }
        EntityKeys entityKeys = scope.isEntity() ? requireEntityKeys(this) : null;
        Unwrapped[] out = new Unwrapped[items.size()];
        java.util.List<Integer> ownAt = new java.util.ArrayList<>();
        java.util.List<String> own = new java.util.ArrayList<>();
        java.util.List<Integer> customerAt = new java.util.ArrayList<>();
        java.util.List<String> customer = new java.util.ArrayList<>();
        for (int i = 0; i < out.length; i++) {
            try {
                if (checkEntity(scope, items.get(i)) != null) {
                    ownAt.add(i);
                    own.add(KeyScope.untagged(items.get(i)));
                } else {
                    customerAt.add(i);
                    customer.add(items.get(i));
                }
            } catch (CryptoException e) {
                out[i] = Unwrapped.failed(e);
            }
        }
        boolean done = false;
        try {
            if (!own.isEmpty()) {
                fill(out, ownAt, entityKeys.unwrapAll(scope.customer(), scope.entity().orElseThrow(), own), id());
            }
            if (!customer.isEmpty()) {
                fill(out, customerAt, unwrapAll(scope.customer(), customer), id());
            }
            done = true;
            return java.util.List.of(out);
        } finally {
            if (!done) {
                for (Unwrapped u : out) {
                    if (u != null) {
                        u.close();
                    }
                }
            }
        }
    }

    /**
     * {@code wrapped} under the latest version of the {@code target} scope's key. Under the same key it is rewrapped
     * in the key service, without the data key leaving it. Under the customer's key with an entity as the target (the
     * move to entity keys), the data key is opened with the customer's key and wrapped with the entity's, then wiped:
     * the app sees it for that moment, as on every read. From an entity back to the customer, or to another entity:
     * {@link CryptoError#CRYPTO_WRONG_ENTITY}, nothing called.
     */
    default String rewrap(KeyScope target, String wrapped) {
        UUID entity = checkEntity(target, wrapped);
        if (entity != null) {
            return target.tag(requireEntityKeys(this).rewrap(target.customer(), entity, KeyScope.untagged(wrapped)));
        }
        if (!target.isEntity()) {
            return rewrap(target.customer(), wrapped);
        }
        EntityKeys entityKeys = requireEntityKeys(this);
        byte[] dataKey = unwrap(target.customer(), wrapped);
        try {
            return target.tag(entityKeys.wrap(target.customer(), target.entity().orElseThrow(), dataKey));
        } finally {
            Arrays.fill(dataKey, (byte) 0);
        }
    }

    /** The key version {@code wrapped} was made with, of whichever key {@link KeyScope#of} names. Calls nothing. */
    default int keyVersion(String wrapped) {
        return KeyScope.entityOf(wrapped) != null
                ? requireEntityKeys(this).versionOf(KeyScope.untagged(wrapped)) : versionOf(wrapped);
    }

    /** Adds a version to the scope's wrapping key. The set-up step's job. */
    default int rotate(KeyScope scope) {
        return scope.isEntity() ? requireEntityKeys(this).rotate(scope.customer(), scope.entity().orElseThrow())
                : rotate(scope.customer());
    }

    /**
     * Switches off the wrapping key's versions below {@code version} (Vault: {@code min_decryption_version}). Only
     * {@link com.documentplatform.crypto.versions.KeyVersionRaise} calls it, after its checks; a key service whose login
     * may not do it refuses with {@link CryptoError#CRYPTO_PERMISSION_DENIED}. Not offered by default.
     */
    default void raiseLowestUsable(KeyScope scope, int version) {
        throw new CryptoException(CryptoError.CRYPTO_PERMISSION_DENIED, "key service " + id()
                + " cannot raise a key's lowest usable version");
    }

    /**
     * The entity named in front of {@code wrapped} when it is the scope's own; null for data under the customer's key.
     * {@link CryptoError#CRYPTO_WRONG_ENTITY} for another entity, or any entity under the customer's scope.
     */
    private static UUID checkEntity(KeyScope scope, String wrapped) {
        Objects.requireNonNull(scope, "scope");
        UUID entity = KeyScope.entityOf(wrapped);
        if (entity == null) {
            return null;
        }
        if (scope.entity().filter(entity::equals).isEmpty()) {
            throw new CryptoException(CryptoError.CRYPTO_WRONG_ENTITY, "the data belongs to entity " + entity + ", "
                    + scope.entity().map(e -> "not to entity " + e).orElse("and the customer's own key was asked for"));
        }
        return entity;
    }

    private static EntityKeys requireEntityKeys(KeyService keys) {
        return keys.entityKeys().orElseThrow(() -> new CryptoException(CryptoError.CRYPTO_ENTITY_KEYS_UNSUPPORTED,
                "key service " + keys.id() + " has no keys per entity"));
    }

    private static void fill(Unwrapped[] out, java.util.List<Integer> at, java.util.List<Unwrapped> got, String id) {
        if (got.size() != at.size()) {
            Unwrapped.closeAll(got);
            throw new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR, "key service " + id
                    + " did not give one result per item");
        }
        for (int n = 0; n < got.size(); n++) {
            out[at.get(n)] = got.get(n);
        }
    }

    /**
     * The wrapping keys per entity of a key service: one per entity of a customer, beside the customer's own key. The
     * texts these calls take and give are the key service's own, without the entity in front: apps use the
     * {@link KeyScope} calls of {@link KeyService}, which add and check it.
     */
    interface EntityKeys {

        /** Creates the entity's wrapping key if it does not exist; does nothing if it does. */
        void create(CustomerId customer, UUID entity);

        /** {@link CryptoError#CRYPTO_KEY_MISSING} if the entity has no key. */
        KeyVersions versions(CustomerId customer, UUID entity);

        DataKey newDataKey(CustomerId customer, UUID entity);

        byte[] unwrap(CustomerId customer, UUID entity, String wrapped);

        /** As {@link KeyService#unwrapAll(CustomerId, java.util.List)}; the default makes one call per item. */
        default java.util.List<Unwrapped> unwrapAll(CustomerId customer, UUID entity, java.util.List<String> wrapped) {
            java.util.List<Unwrapped> out = new java.util.ArrayList<>(wrapped.size());
            boolean done = false;
            try {
                for (String item : wrapped) {
                    try {
                        out.add(Unwrapped.opened(unwrap(customer, entity, item)));
                    } catch (CryptoException e) {
                        if (!Unwrapped.isItemError(e.code())) {
                            throw e;
                        }
                        out.add(Unwrapped.failed(e));
                    }
                }
                done = true;
                return java.util.List.copyOf(out);
            } finally {
                if (!done) {
                    Unwrapped.closeAll(out);
                }
            }
        }

        String rewrap(CustomerId customer, UUID entity, String wrapped);

        /**
         * {@code dataKey} wrapped by the latest version of the entity's key: the move of data from the customer's key.
         * Never creates the key ({@link CryptoError#CRYPTO_KEY_MISSING}).
         */
        String wrap(CustomerId customer, UUID entity, byte[] dataKey);

        int rotate(CustomerId customer, UUID entity);

        int versionOf(String wrapped);
    }

    /** Whether the key service answers and can serve calls. Never throws. */
    Health health();

    /**
     * The versions of one key: new data is protected with {@code latest}; versions from {@code lowestUsable} to
     * {@code latest} still unwrap (or, for a fingerprint key, still compute).
     */
    record KeyVersions(int latest, int lowestUsable) {
        public KeyVersions {
            if (latest < 1 || lowestUsable < 1 || lowestUsable > latest) {
                throw new IllegalArgumentException("Key versions: latest " + latest + ", lowest usable "
                        + lowestUsable);
            }
        }
    }

    /**
     * A data key: the plaintext key (32 bytes) for one encryption, and the same key wrapped by version
     * {@code version} of the customer's wrapping key, to store with the data. {@link #close()} wipes the plaintext.
     * {@code toString()} shows neither.
     */
    final class DataKey implements AutoCloseable {
        private final byte[] key;
        private final String wrapped;
        private final int version;

        public DataKey(byte[] key, String wrapped, int version) {
            Objects.requireNonNull(key, "key");
            if (key.length != 32) {
                throw new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR,
                        "the key service gave a data key that is not 256 bits");
            }
            this.key = key;
            this.wrapped = Objects.requireNonNull(wrapped, "wrapped");
            this.version = version;
        }

        /** The plaintext key itself (not a copy): use it, then {@link #close()}. */
        public byte[] key() {
            return key;
        }

        public String wrapped() {
            return wrapped;
        }

        public int version() {
            return version;
        }

        @Override
        public void close() {
            Arrays.fill(key, (byte) 0);
        }

        @Override
        public String toString() {
            return "DataKey[version " + version + "]";
        }
    }

    /** The key service's state for a health check. {@code code} is null when it is {@code UP}. */
    record Health(Status status, String keyService, CryptoError code, String message) {
        public enum Status { UP, DOWN }

        public boolean up() {
            return status == Status.UP;
        }
    }
}
