package com.documentplatform.crypto.vault;

import com.documentplatform.crypto.CryptoError;
import com.documentplatform.crypto.CryptoException;
import com.documentplatform.crypto.CustomerId;
import com.documentplatform.crypto.KeyDestruction;
import com.documentplatform.crypto.KeyScope;
import com.documentplatform.crypto.KeyService;
import com.documentplatform.crypto.Unwrapped;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The key service on HashiCorp Vault's Transit engine. Each customer has two Transit keys of type
 * {@code aes256-gcm96}, never exportable:
 * <ul>
 *   <li>{@code <prefix><customer hex>}: the wrapping key ({@code datakey/plaintext}, {@code decrypt},
 *       {@code rewrap}, {@code keys/.../rotate});</li>
 *   <li>{@code <prefix><customer hex>-fp}: the fingerprint key ({@code hmac}, SHA-256, with an explicit version);</li>
 *   <li>{@code <prefix><customer hex>-e-<entity hex>}: one wrapping key per entity, when entity keys are used
 *       (as the customer's wrapping key, and {@code encrypt} to move data from the customer's key).</li>
 * </ul>
 * The default prefix is {@value #DEFAULT_PREFIX}, so a policy can name the customers' keys as
 * {@code transit/.../customer-*}. Key creation and rotation are for the set-up step's credentials; the app's runtime
 * policy needs only datakey, decrypt, rewrap, hmac and reading the keys (see {@code docs/design/crypto.md}).
 *
 * <p>Failures: unreachable, TLS, sealed, login refused, permission denied, key missing, key version switched off
 * (below {@code min_decryption_version}: {@link CryptoError#CRYPTO_KEY_DISABLED}), ciphertext invalid. No message
 * holds a key, a wrapped key or a value.
 */
public final class VaultKeyService implements KeyService {

    public static final String ID = "vault-transit";
    public static final String DEFAULT_MOUNT = "transit";
    public static final String DEFAULT_PREFIX = "customer-";
    public static final String FINGERPRINT_SUFFIX = "-fp";
    /** Between the customer and the entity in the name of an entity's wrapping key. */
    public static final String ENTITY_INFIX = "-e-";

    private static final Pattern PREFIX = Pattern.compile("[a-z0-9][a-z0-9_-]{0,47}");
    private static final Pattern WRAPPED = Pattern.compile("vault:v([1-9][0-9]{0,8}):[A-Za-z0-9+/=]{1,4096}");
    private static final Pattern HMAC = Pattern.compile("vault:v([1-9][0-9]{0,8}):([A-Za-z0-9+/=]{1,128})");

    private final VaultClient vault;
    private final String mount;
    private final String prefix;

    /**
     * @param vault  the client (its login is the app's)
     * @param mount  the Transit mount, normally {@value #DEFAULT_MOUNT}
     * @param prefix the start of every customer key name, normally {@value #DEFAULT_PREFIX}
     */
    public VaultKeyService(VaultClient vault, String mount, String prefix) {
        this.vault = Objects.requireNonNull(vault, "vault");
        this.mount = VaultClient.checkMount(mount, "the Transit mount");
        if (prefix == null || !PREFIX.matcher(prefix).matches()) {
            throw new CryptoException(CryptoError.CRYPTO_SETTINGS_INVALID,
                    "the key prefix is 1 to 48 of a-z 0-9 _ - and starts with a letter or digit");
        }
        this.prefix = prefix;
    }

    public VaultKeyService(VaultClient vault) {
        this(vault, DEFAULT_MOUNT, DEFAULT_PREFIX);
    }

    @Override
    public String id() {
        return ID;
    }

    /** The name of the customer's wrapping key in Transit. */
    public String wrappingKeyName(CustomerId customer) {
        return prefix + Objects.requireNonNull(customer, "customer").hex();
    }

    /** The name of the scope's wrapping key in Transit: the customer's, or one entity's. */
    public String wrappingKeyName(KeyScope scope) {
        Objects.requireNonNull(scope, "scope");
        return scope.isEntity() ? wrappingKeyName(scope.customer()) + ENTITY_INFIX + scope.entityHex()
                : wrappingKeyName(scope.customer());
    }

    /** The name of the customer's fingerprint key in Transit. */
    public String fingerprintKeyName(CustomerId customer) {
        return wrappingKeyName(customer) + FINGERPRINT_SUFFIX;
    }

    @Override
    public void createKeys(CustomerId customer) {
        for (String name : new String[]{wrappingKeyName(customer), fingerprintKeyName(customer)}) {
            createKey(name);
        }
    }

    private void createKey(String name) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "aes256-gcm96");
        body.put("exportable", false);
        body.put("allow_plaintext_backup", false);
        VaultClient.Reply r = vault.call("POST", "/v1/" + mount + "/keys/" + name, VaultJson.write(body));
        vault.expectOk(r, "creating key " + name);
    }

    @Override
    public KeyVersions wrappingKey(CustomerId customer) {
        return versions(wrappingKeyName(customer));
    }

    @Override
    public KeyVersions fingerprintKey(CustomerId customer) {
        return versions(fingerprintKeyName(customer));
    }

    @Override
    public DataKey newDataKey(CustomerId customer) {
        return newDataKey(wrappingKeyName(customer));
    }

    private DataKey newDataKey(String name) {
        VaultClient.Reply r = vault.call("POST", "/v1/" + mount + "/datakey/plaintext/" + name,
                VaultJson.write(Map.of("bits", 256)));
        check(r, name, "making a data key with key " + name);
        Map<String, Object> data = data(r, name);
        String wrapped = VaultJson.string(data, "ciphertext").orElse("");
        Matcher m = WRAPPED.matcher(wrapped);
        if (!m.matches()) {
            throw new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR, "the data key reply for key " + name
                    + " has no wrapped key");
        }
        return new DataKey(decode(VaultJson.string(data, "plaintext").orElse(""), name), wrapped,
                Integer.parseInt(m.group(1)));
    }

    @Override
    public byte[] unwrap(CustomerId customer, String wrapped) {
        return unwrap(wrappingKeyName(customer), wrapped);
    }

    private byte[] unwrap(String name, String wrapped) {
        int version = versionOf(wrapped);
        VaultClient.Reply r = vault.call("POST", "/v1/" + mount + "/decrypt/" + name,
                VaultJson.write(Map.of("ciphertext", wrapped)));
        check(r, name, unwrapping(name, version));
        return dataKey(VaultJson.string(data(r, name), "plaintext").orElse(""), name);
    }

    /**
     * One {@code decrypt} call with a {@code batch_input} of all items. {@code partial_failure_response_code} 200 asks
     * for a plain answer when some items fail; when all fail Vault still answers 400, with the results. A text that is
     * no Transit ciphertext is refused here, as by {@link #unwrap}, and not sent.
     */
    @Override
    public List<Unwrapped> unwrapAll(CustomerId customer, List<String> wrapped) {
        return unwrapAll(wrappingKeyName(customer), wrapped);
    }

    private List<Unwrapped> unwrapAll(String name, List<String> wrapped) {
        List<String> items = List.copyOf(wrapped);
        if (items.size() > MAX_BATCH) {
            throw new IllegalArgumentException("A batch has at most " + MAX_BATCH + " items");
        }
        Unwrapped[] out = new Unwrapped[items.size()];
        List<Integer> sent = new ArrayList<>();
        List<Map<String, Object>> batch = new ArrayList<>();
        for (int i = 0; i < out.length; i++) {
            try {
                versionOf(items.get(i));
                sent.add(i);
                batch.add(Map.of("ciphertext", items.get(i)));
            } catch (CryptoException e) {
                out[i] = Unwrapped.failed(e);
            }
        }
        if (batch.isEmpty()) {
            return List.of(out);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("batch_input", batch);
        body.put("partial_failure_response_code", 200);
        VaultClient.Reply r = vault.call("POST", "/v1/" + mount + "/decrypt/" + name, VaultJson.write(body));
        Object results = VaultJson.object(r.body(), "data").map(d -> d.get("batch_results")).orElse(null);
        if (!r.ok() && !(r.status() == 400 && results != null)) {
            CryptoException e = failure(r, name, "unwrapping " + batch.size() + " data keys with key " + name);
            // Without results, Vault's refusal is about the call, not about an item.
            throw e.code() != CryptoError.CRYPTO_CIPHERTEXT_INVALID ? e
                    : new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR, e.reason());
        }
        if (!(results instanceof List<?> list) || list.size() != batch.size()) {
            throw notOnePerItem(name);
        }
        boolean done = false;
        try {
            for (int n = 0; n < list.size(); n++) {
                int i = sent.get(n);
                out[i] = unwrapped(list.get(n), name, versionOf(items.get(i)));
            }
            done = true;
            return List.of(out);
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

    /** One entry of {@code batch_results}. */
    private static Unwrapped unwrapped(Object result, String name, int version) {
        if (!(result instanceof Map<?, ?> m)) {
            throw notOnePerItem(name);
        }
        CryptoException failure;
        if (m.get("error") instanceof String error && !error.isBlank()) {
            failure = refused(VaultClient.tidy(error), name, unwrapping(name, version));
        } else if (m.get("plaintext") instanceof String plaintext) {
            try {
                return Unwrapped.opened(dataKey(plaintext, name));
            } catch (CryptoException e) {
                failure = e;
            }
        } else {
            throw notOnePerItem(name);
        }
        if (!Unwrapped.isItemError(failure.code())) {
            throw failure;
        }
        return Unwrapped.failed(failure);
    }

    private static CryptoException notOnePerItem(String name) {
        return new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR, "the decrypt reply for key " + name
                + " does not hold one result per item");
    }

    private static String unwrapping(String name, int version) {
        return "unwrapping a data key with key " + name + " version " + version;
    }

    private static byte[] dataKey(String plaintext, String name) {
        byte[] key = decode(plaintext, name);
        if (key.length != 32) {
            java.util.Arrays.fill(key, (byte) 0);
            throw new CryptoException(CryptoError.CRYPTO_CIPHERTEXT_INVALID, "the wrapped data key for key " + name
                    + " is not a 256-bit key");
        }
        return key;
    }

    @Override
    public String rewrap(CustomerId customer, String wrapped) {
        return rewrap(wrappingKeyName(customer), wrapped);
    }

    private String rewrap(String name, String wrapped) {
        int version = versionOf(wrapped);
        VaultClient.Reply r = vault.call("POST", "/v1/" + mount + "/rewrap/" + name,
                VaultJson.write(Map.of("ciphertext", wrapped)));
        check(r, name, "rewrapping a data key with key " + name + " version " + version);
        String again = VaultJson.string(data(r, name), "ciphertext").orElse("");
        if (!WRAPPED.matcher(again).matches()) {
            throw new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR, "the rewrap reply for key " + name
                    + " has no wrapped key");
        }
        return again;
    }

    @Override
    public int versionOf(String wrapped) {
        Matcher m = wrapped == null ? null : WRAPPED.matcher(wrapped);
        if (m == null || !m.matches()) {
            throw new CryptoException(CryptoError.CRYPTO_CIPHERTEXT_INVALID,
                    "the wrapped data key is not a Vault Transit ciphertext");
        }
        return Integer.parseInt(m.group(1));
    }

    @Override
    public int rotate(CustomerId customer) {
        return rotate(wrappingKeyName(customer));
    }

    /** {@code POST keys/<name>/config} with {@code min_decryption_version} only; needs the raise policy's login. */
    @Override
    public void raiseLowestUsable(KeyScope scope, int version) {
        String name = wrappingKeyName(scope);
        VaultClient.Reply r = vault.call("POST", "/v1/" + mount + "/keys/" + name + "/config",
                VaultJson.write(Map.of("min_decryption_version", version)));
        check(r, name, "raising the lowest version of key " + name);
    }

    private int rotate(String name) {
        VaultClient.Reply r = vault.call("POST", "/v1/" + mount + "/keys/" + name + "/rotate", null);
        check(r, name, "rotating key " + name);
        return versions(name).latest();
    }

    @Override
    public Optional<EntityKeys> entityKeys() {
        return Optional.of(entities);
    }

    private final EntityKeys entities = new EntityKeys() {
        private String name(CustomerId customer, UUID entity) {
            return wrappingKeyName(KeyScope.entity(customer, entity));
        }

        @Override
        public void create(CustomerId customer, UUID entity) {
            createKey(name(customer, entity));
        }

        @Override
        public KeyVersions versions(CustomerId customer, UUID entity) {
            return VaultKeyService.this.versions(name(customer, entity));
        }

        @Override
        public DataKey newDataKey(CustomerId customer, UUID entity) {
            return VaultKeyService.this.newDataKey(name(customer, entity));
        }

        @Override
        public byte[] unwrap(CustomerId customer, UUID entity, String wrapped) {
            return VaultKeyService.this.unwrap(name(customer, entity), wrapped);
        }

        @Override
        public List<Unwrapped> unwrapAll(CustomerId customer, UUID entity, List<String> wrapped) {
            return VaultKeyService.this.unwrapAll(name(customer, entity), wrapped);
        }

        @Override
        public String rewrap(CustomerId customer, UUID entity, String wrapped) {
            return VaultKeyService.this.rewrap(name(customer, entity), wrapped);
        }

        /**
         * Transit {@code encrypt} of the data key. The app's policy has {@code update} on {@code encrypt}, not
         * {@code create}, so Vault never creates a missing key here. Vault refuses that as a create the login may not
         * do (HTTP 403), so after a 403 the key is read: when it is not there the answer is {@code CRYPTO_KEY_MISSING},
         * which tells IT to run the set-up step, not to change the policy.
         */
        @Override
        public String wrap(CustomerId customer, UUID entity, byte[] dataKey) {
            String name = name(customer, entity);
            VaultClient.Reply r = vault.call("POST", "/v1/" + mount + "/encrypt/" + name,
                    VaultJson.write(Map.of("plaintext", Base64.getEncoder().encodeToString(dataKey))));
            if (r.status() == 403) {
                VaultKeyService.this.versions(name);
            }
            check(r, name, "wrapping a data key with key " + name);
            String wrapped = VaultJson.string(data(r, name), "ciphertext").orElse("");
            if (!WRAPPED.matcher(wrapped).matches()) {
                throw new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR, "the encrypt reply for key " + name
                        + " has no wrapped key");
            }
            return wrapped;
        }

        @Override
        public int rotate(CustomerId customer, UUID entity) {
            return VaultKeyService.this.rotate(name(customer, entity));
        }

        @Override
        public int versionOf(String wrapped) {
            return VaultKeyService.this.versionOf(wrapped);
        }
    };

    @Override
    public byte[] fingerprint(CustomerId customer, int version, byte[] input) {
        Objects.requireNonNull(input, "input");
        String name = fingerprintKeyName(customer);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("input", Base64.getEncoder().encodeToString(input));
        body.put("key_version", version);
        body.put("algorithm", "sha2-256");
        VaultClient.Reply r = vault.call("POST", "/v1/" + mount + "/hmac/" + name, VaultJson.write(body));
        check(r, name, "a fingerprint with key " + name + " version " + version);
        return mac(VaultJson.string(data(r, name), "hmac").orElse(""), name, version);
    }

    /** One {@code hmac} call with a {@code batch_input} of all inputs. */
    @Override
    public java.util.List<byte[]> fingerprints(CustomerId customer, int version, java.util.List<byte[]> inputs) {
        Objects.requireNonNull(inputs, "inputs");
        if (inputs.isEmpty()) {
            return java.util.List.of();
        }
        String name = fingerprintKeyName(customer);
        java.util.List<Map<String, Object>> batch = new java.util.ArrayList<>();
        for (byte[] input : inputs) {
            batch.add(Map.of("input", Base64.getEncoder().encodeToString(Objects.requireNonNull(input, "input"))));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("batch_input", batch);
        body.put("key_version", version);
        body.put("algorithm", "sha2-256");
        VaultClient.Reply r = vault.call("POST", "/v1/" + mount + "/hmac/" + name, VaultJson.write(body));
        check(r, name, inputs.size() + " fingerprints with key " + name + " version " + version);
        Object results = data(r, name).get("batch_results");
        if (!(results instanceof java.util.List<?> list) || list.size() != inputs.size()) {
            throw new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR, "the hmac reply for key " + name
                    + " does not hold one result per input");
        }
        java.util.List<byte[]> out = new java.util.ArrayList<>(list.size());
        for (Object item : list) {
            @SuppressWarnings("unchecked")
            Map<String, Object> m = item instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
            if (VaultJson.string(m, "error").filter(e -> !e.isBlank()).isPresent()) {
                throw new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR, "the key service refused a "
                        + "fingerprint in a batch with key " + name + " version " + version);
            }
            out.add(mac(VaultJson.string(m, "hmac").orElse(""), name, version));
        }
        return out;
    }

    private static byte[] mac(String hmac, String name, int version) {
        Matcher m = HMAC.matcher(hmac);
        if (!m.matches() || Integer.parseInt(m.group(1)) != version) {
            throw new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR, "the hmac reply for key " + name
                    + " is not a fingerprint by version " + version);
        }
        byte[] mac = decode(m.group(2), name);
        if (mac.length != 32) {
            throw new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR, "the hmac reply for key " + name
                    + " is not HMAC-SHA256");
        }
        return mac;
    }

    /**
     * Lists the Transit keys ({@code LIST keys}) to find the customer's entity keys, before anything changes: a login
     * that may not list them is refused with {@code CRYPTO_PERMISSION_DENIED} and nothing is destroyed, so no entity's
     * key can be left behind by a certificate that says all keys are gone. Then for each of the customer's keys (its
     * wrapping key, its fingerprint key, each entity's wrapping key): reads its versions, allows its deletion
     * ({@code keys/<name>/config deletion_allowed=true}), deletes it ({@code DELETE keys/<name>}), then checks it is
     * gone. Needs {@code read} and {@code delete} on {@code transit/keys/customer-*} and {@code update} on
     * {@code transit/keys/customer-*}{@code /config}, and {@code list} on {@code transit/keys}: the offboard policy, given alone to the offboarding run. Before
     * changing a key, the login's own rights on it are asked ({@code sys/capabilities-self}, allowed by Vault's default
     * policy): a login without {@code delete} (the set-up policy, the runtime policy), and a login whose rights Vault
     * cannot report, are refused with {@code CRYPTO_PERMISSION_DENIED} and nothing is changed (P044, SEC-48: the key is
     * never left marked {@code deletion_allowed} by a delete that then fails).
     */
    @Override
    public KeyDestruction destroyCustomerKeys(CustomerId customer) {
        List<String> entityKeys = entityKeyNames(customer);
        List<KeyDestruction.Key> keys = new ArrayList<>();
        keys.add(destroy(KeyDestruction.Role.WRAPPING, wrappingKeyName(customer)));
        keys.add(destroy(KeyDestruction.Role.FINGERPRINT, fingerprintKeyName(customer)));
        for (String name : entityKeys) {
            keys.add(destroy(KeyDestruction.Role.ENTITY_WRAPPING, name));
        }
        return new KeyDestruction(customer, ID, keys, Instant.now());
    }

    /** The names of the customer's entity keys in Transit, sorted. Throws if Vault does not list them. */
    private List<String> entityKeyNames(CustomerId customer) {
        VaultClient.Reply r = vault.call("GET", "/v1/" + mount + "/keys?list=true", null);
        if (r.status() == 404) {
            return List.of();
        }
        if (!r.ok()) {
            CryptoException e = vault.failure(r, "listing the Transit keys to find the customer's entity keys");
            if (e.code() == CryptoError.CRYPTO_PERMISSION_DENIED) {
                throw new CryptoException(CryptoError.CRYPTO_PERMISSION_DENIED, vault.where() + ": this login may not "
                        + "list the Transit keys, so the customer's entity keys cannot be found; give the offboarding "
                        + "login the current platform-crypto-offboard policy (list on transit/keys). Nothing was "
                        + "changed.");
            }
            throw e;
        }
        Object names = data(r, "list").get("keys");
        if (!(names instanceof List<?> list)) {
            throw new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR, "the list of Transit keys has no names");
        }
        Pattern ofCustomer = Pattern.compile(Pattern.quote(wrappingKeyName(customer) + ENTITY_INFIX) + "[0-9a-f]{32}");
        return list.stream().filter(String.class::isInstance).map(String.class::cast)
                .filter(n -> ofCustomer.matcher(n).matches()).sorted().toList();
    }

    private KeyDestruction.Key destroy(KeyDestruction.Role role, String name) {
        KeyVersions v;
        try {
            v = versions(name);
        } catch (CryptoException e) {
            if (e.code() == CryptoError.CRYPTO_KEY_MISSING) {
                return KeyDestruction.Key.absent(role, name);
            }
            throw e;
        }
        requireDelete(name);
        VaultClient.Reply r = vault.call("POST", "/v1/" + mount + "/keys/" + name + "/config",
                VaultJson.write(Map.of("deletion_allowed", true)));
        check(r, name, "allowing deletion of key " + name);
        r = vault.call("DELETE", "/v1/" + mount + "/keys/" + name, null);
        check(r, name, "deleting key " + name);
        r = vault.call("GET", "/v1/" + mount + "/keys/" + name, null);
        if (r.status() != 404) {
            throw new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR, "key " + name + " is still there after it"
                    + " was deleted (HTTP " + r.status() + ")");
        }
        return KeyDestruction.Key.destroyed(role, name, v.latest());
    }

    /** Refuses, before anything changes, a login that may not delete the key (see {@link #destroyCustomerKeys}). */
    private void requireDelete(String name) {
        String path = mount + "/keys/" + name;
        VaultClient.Reply r = vault.call("POST", "/v1/sys/capabilities-self",
                VaultJson.write(Map.of("paths", List.of(path))));
        Object caps = r.ok() ? r.body().get(path) : null;
        if (r.ok() && !(caps instanceof List<?>)) {
            caps = r.body().get("capabilities");
        }
        if (!(caps instanceof List<?> list)) {
            throw new CryptoException(CryptoError.CRYPTO_PERMISSION_DENIED, vault.where() + ": the rights of this login "
                    + "on key " + name + " could not be checked (sys/capabilities-self, HTTP " + r.status() + "); "
                    + "nothing was changed. Give the offboarding login Vault's default policy and platform-crypto-"
                    + "offboard.");
        }
        if (!list.contains("delete") && !list.contains("root")) {
            throw new CryptoException(CryptoError.CRYPTO_PERMISSION_DENIED, vault.where() + ": this login may not "
                    + "delete key " + name + "; destroying a customer's keys needs the platform-crypto-offboard "
                    + "policy (given alone to the offboarding run). Nothing was changed.");
        }
    }

    @Override
    public Health health() {
        return vault.health(ID);
    }

    @Override
    public String toString() {
        return "VaultKeyService[" + vault.where() + ", mount " + mount + ", prefix " + prefix + "]";
    }

    // ---- inside ----

    private KeyVersions versions(String name) {
        VaultClient.Reply r = vault.call("GET", "/v1/" + mount + "/keys/" + name, null);
        if (r.status() == 404) {
            throw missing(name);
        }
        vault.expectOk(r, "reading key " + name);
        Map<String, Object> data = data(r, name);
        int latest = VaultJson.integer(data, "latest_version").map(Long::intValue).orElse(0);
        int lowest = VaultJson.integer(data, "min_decryption_version").map(Long::intValue).orElse(1);
        if (latest < 1) {
            throw new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR, "key " + name + " has no versions");
        }
        return new KeyVersions(latest, Math.max(1, Math.min(lowest, latest)));
    }

    /** Maps Transit's 400 answers to their specific codes; everything else as the client does. */
    private void check(VaultClient.Reply r, String name, String what) {
        if (!r.ok()) {
            throw failure(r, name, what);
        }
    }

    private CryptoException failure(VaultClient.Reply r, String name, String what) {
        return switch (r.status()) {
            case 404 -> missing(name);
            case 400 -> refused(r.error(), name, what);
            default -> vault.failure(r, what);
        };
    }

    /** The specific code for Transit's error text: of a whole call (HTTP 400) or of one item of a batch. */
    private static CryptoException refused(String error, String name, String what) {
        String e = error.toLowerCase(Locale.ROOT);
        if (e.contains("not found") || e.contains("no existing key")) {
            return missing(name);
        }
        if (e.contains("too old") || e.contains("disallowed by policy") || e.contains("disabled")) {
            return new CryptoException(CryptoError.CRYPTO_KEY_DISABLED, what + ": that key version is switched"
                    + " off (below the key's lowest usable version)");
        }
        if (e.contains("version") && (e.contains("not") || e.contains("invalid")) && what.contains("fingerprint")) {
            return new CryptoException(CryptoError.CRYPTO_KEY_DISABLED, what + ": that key version cannot be"
                    + " used");
        }
        return new CryptoException(CryptoError.CRYPTO_CIPHERTEXT_INVALID, what + ": Vault refused the input ("
                + error + ")");
    }

    private static CryptoException missing(String name) {
        return new CryptoException(CryptoError.CRYPTO_KEY_MISSING, "Vault has no Transit key " + name
                + "; the set-up step creates the customer's keys");
    }

    private static Map<String, Object> data(VaultClient.Reply r, String name) {
        return VaultJson.object(r.body(), "data").orElseThrow(() -> new CryptoException(
                CryptoError.CRYPTO_KEY_SERVICE_ERROR, "the reply for key " + name + " has no data"));
    }

    private static byte[] decode(String base64, String name) {
        try {
            return Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            throw new CryptoException(CryptoError.CRYPTO_KEY_SERVICE_ERROR, "the reply for key " + name
                    + " is not Base64");
        }
    }
}
