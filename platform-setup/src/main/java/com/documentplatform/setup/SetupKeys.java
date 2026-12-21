package com.documentplatform.setup;

import com.documentplatform.crypto.CryptoError;
import com.documentplatform.crypto.CryptoException;
import com.documentplatform.crypto.CustomerId;
import com.documentplatform.crypto.KeyScope;
import com.documentplatform.crypto.KeyService;
import com.documentplatform.crypto.vault.VaultEnvironment;

import com.documentplatform.identity.EntityUuid;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.Objects;

/**
 * The customer's keys in the key service: setup creates them (wrapping key and fingerprint key, and one wrapping key
 * per licensed entity slot, see
 * {@code docs/design/crypto.md}) with a login given to this run only, under the {@code platform-crypto-setup} policy.
 * The running app's policy cannot create or rotate keys. Existing keys are left alone, so a rerun is safe.
 *
 * <p>Key service settings come from the environment only (never from a file, never printed):
 * <pre>
 * PLATFORM_SETUP_VAULT_ADDR           Vault's address (https://vault.internal:8200)
 * PLATFORM_SETUP_VAULT_NAMESPACE      optional (Vault Enterprise / HCP)
 * one login:
 *   PLATFORM_SETUP_VAULT_TOKEN        a token with the platform-crypto-setup policy
 *   PLATFORM_SETUP_VAULT_TOKEN_FILE   a file holding such a token
 *   PLATFORM_SETUP_VAULT_ROLE_ID and PLATFORM_SETUP_VAULT_SECRET_ID   an AppRole login
 *     (PLATFORM_SETUP_VAULT_APPROLE_MOUNT, default approle)
 * PLATFORM_SETUP_VAULT_TRANSIT_MOUNT  default transit
 * PLATFORM_SETUP_VAULT_KEY_PREFIX     default customer- (the same as the app's)
 * </pre>
 */
final class SetupKeys {

    public static final String VAULT_ADDR = "PLATFORM_SETUP_VAULT_ADDR";
    public static final String VAULT_NAMESPACE = "PLATFORM_SETUP_VAULT_NAMESPACE";
    public static final String VAULT_TOKEN = "PLATFORM_SETUP_VAULT_TOKEN";
    public static final String VAULT_TOKEN_FILE = "PLATFORM_SETUP_VAULT_TOKEN_FILE";
    public static final String VAULT_ROLE_ID = "PLATFORM_SETUP_VAULT_ROLE_ID";
    public static final String VAULT_SECRET_ID = "PLATFORM_SETUP_VAULT_SECRET_ID";
    public static final String VAULT_APPROLE_MOUNT = "PLATFORM_SETUP_VAULT_APPROLE_MOUNT";
    public static final String VAULT_TRANSIT_MOUNT = "PLATFORM_SETUP_VAULT_TRANSIT_MOUNT";
    public static final String VAULT_KEY_PREFIX = "PLATFORM_SETUP_VAULT_KEY_PREFIX";

    /** A key service for one setup run, and what to do when the run is over (Vault: revoke the login). */
    public record Connection(KeyService keys, Runnable close) {
        public Connection {
            Objects.requireNonNull(keys, "keys");
            Objects.requireNonNull(close, "close");
        }
    }

    /** How setup reaches the key service; the default reads the environment ({@link #vault}). */
    @FunctionalInterface
    public interface Connector {
        Connection connect(Map<String, String> env);
    }

    /** What the keys step found. */
    enum State {
        /** The customer's keys are missing: apply creates them. */
        CREATE,
        /** Both keys exist: left alone. */
        PRESENT,
        /** --no-customer-keys: not looked at. */
        SKIPPED
    }

    private SetupKeys() {
    }

    /** The default connector: Vault Transit, settings from the environment. */
    public static Connection vault(Map<String, String> env) {
        try {
            VaultEnvironment.Connection c = VaultEnvironment.connect(env, VaultEnvironment.SETUP);
            return new Connection(c.keys(), c::close);
        } catch (CryptoException e) {
            throw new SetupException(SetupRefusal.SETUP_KEY_SERVICE_SETTINGS_MISSING, e.reason());
        }
    }

    /** Whether the customer's keys exist (read only). */
    static State check(KeyService keys, CustomerId customer) {
        try {
            keys.wrappingKey(customer);
            keys.fingerprintKey(customer);
            return State.PRESENT;
        } catch (CryptoException e) {
            if (e.code() == CryptoError.CRYPTO_KEY_MISSING) {
                return State.CREATE;
            }
            throw failed(e);
        } catch (RuntimeException e) {
            throw failed(e);
        }
    }

    /** Creates whichever of the customer's keys is missing. */
    static void create(KeyService keys, CustomerId customer) {
        try {
            keys.createKeys(customer);
            if (check(keys, customer) != State.PRESENT) {
                throw new SetupException(SetupRefusal.SETUP_KEY_SERVICE_FAILED, "The customer's keys are still missing "
                        + "after creating them.");
            }
        } catch (SetupException e) {
            throw e;
        } catch (CryptoException e) {
            throw failed(e);
        } catch (RuntimeException e) {
            throw failed(e);
        }
    }

    /**
     * What the entity keys step found for the licensed slots: the slots whose key is missing (apply creates them) and
     * those whose key exists (left alone), or that the key service has no keys per entity ({@code unsupported}, its
     * id; the step is skipped).
     */
    record EntityKeys(List<String> missing, List<String> present, String unsupported) {
        EntityKeys {
            missing = List.copyOf(missing);
            present = List.copyOf(present);
        }
    }

    /** Whether each licensed slot's entity key exists (read only). */
    static EntityKeys checkEntities(KeyService keys, CustomerId customer, Collection<String> slots) {
        List<String> missing = new ArrayList<>();
        List<String> present = new ArrayList<>();
        try {
            for (String slot : new TreeSet<>(slots)) {
                try {
                    keys.wrappingKey(scope(customer, slot));
                    present.add(slot);
                } catch (CryptoException e) {
                    if (e.code() == CryptoError.CRYPTO_ENTITY_KEYS_UNSUPPORTED) {
                        return new EntityKeys(List.of(), List.of(), keys.id());
                    }
                    if (e.code() != CryptoError.CRYPTO_KEY_MISSING) {
                        throw failed(e);
                    }
                    missing.add(slot);
                }
            }
        } catch (SetupException e) {
            throw e;
        } catch (RuntimeException e) {
            throw failed(e);
        }
        return new EntityKeys(missing, present, null);
    }

    /** Creates the entity keys of {@code slots}, then checks each is there. */
    static void createEntities(KeyService keys, CustomerId customer, List<String> slots) {
        try {
            for (String slot : slots) {
                KeyScope scope = scope(customer, slot);
                keys.createKeys(scope);
                keys.wrappingKey(scope);
            }
        } catch (CryptoException e) {
            throw failed(e);
        } catch (RuntimeException e) {
            throw failed(e);
        }
    }

    /** The key scope of an entity slot: the customer and the slot's entity UUID. */
    static KeyScope scope(CustomerId customer, String slot) {
        return KeyScope.entity(customer, EntityUuid.fromSlotId(slot));
    }

    /**
     * Any other failure of the key service (a plug-in's unchecked exception): its text may hold a login or an
     * address, so only its class is shown.
     */
    static SetupException failed(RuntimeException e) {
        return new SetupException(SetupRefusal.SETUP_KEY_SERVICE_FAILED, "The key service failed ("
                + e.getClass().getSimpleName() + ").");
    }

    static SetupException failed(CryptoException e) {
        return new SetupException(SetupRefusal.SETUP_KEY_SERVICE_FAILED, "The key service refused or failed ("
                + e.getMessage() + ").");
    }
}
