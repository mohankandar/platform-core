package com.documentplatform.crypto;

/**
 * Why an encryption, decryption, fingerprint or key service call failed. Stable codes; the message with each names
 * what was being done and the key or setting involved, never a key, a token, a secret or a value.
 */
public enum CryptoError implements com.documentplatform.errors.PlatformCode {
    /** A setting is missing or not valid (address, mount, key prefix, login). The message names the setting. */
    CRYPTO_SETTINGS_INVALID,
    /** The key service does not answer: connection refused, no route, timeout. */
    CRYPTO_KEY_SERVICE_UNREACHABLE,
    /** The TLS handshake with the key service failed (usually its CA is not in the Java trust store). */
    CRYPTO_KEY_SERVICE_TLS,
    /** The key service is sealed or not ready (Vault: HTTP 503). */
    CRYPTO_KEY_SERVICE_SEALED,
    /** The login to the key service was refused (wrong AppRole role or secret ID, empty token file). */
    CRYPTO_LOGIN_REFUSED,
    /** The key service refused the call: the token or its policy does not allow it (Vault: HTTP 401/403). */
    CRYPTO_PERMISSION_DENIED,
    /** The customer's key does not exist in the key service (not created by the set-up step, or deleted). */
    CRYPTO_KEY_MISSING,
    /**
     * The key, or the key version the data was protected with, is switched off (Vault: below the key's
     * {@code min_decryption_version}; KMS / Key Vault: a disabled key). Rewrap the data while the version is usable.
     */
    CRYPTO_KEY_DISABLED,
    /** The key service answered with something else that is not usable. */
    CRYPTO_KEY_SERVICE_ERROR,
    /** A secret asked for does not exist (Vault KV: no such path). */
    CRYPTO_SECRET_MISSING,
    /** The data belongs to another customer than the one asked for. Refused before any key is used. */
    CRYPTO_WRONG_CUSTOMER,
    /**
     * The data belongs to another entity than the one asked for, or to an entity when the customer's own key was
     * asked for. Refused before any key is used.
     */
    CRYPTO_WRONG_ENTITY,
    /** An entity's key was asked for, but the key service in use has no keys per entity. */
    CRYPTO_ENTITY_KEYS_UNSUPPORTED,
    /**
     * Entity keys are switched on, and an ACTIVE entity has no key in the key service: the app does not start. The
     * message names the slots.
     */
    CRYPTO_ENTITY_KEY_MISSING_AT_START,
    /** A key's lowest usable version is above the oldest version stored data still uses: that data no longer opens. */
    CRYPTO_KEY_VERSION_CUT_OFF,
    /** A store could not say which key versions it uses, or holds items whose version it does not know. */
    CRYPTO_KEY_VERSIONS_UNKNOWN,
    /** Raising the lowest version was refused: a store still holds data under an older version. */
    CRYPTO_KEY_VERSION_IN_USE,
    /** Raising the lowest version was refused: database backups from before the last full rewrap have not all expired. */
    CRYPTO_RAISE_INSIDE_BACKUP_RETENTION,
    /** Raising the lowest version was refused: the version, the retention or the rewrap date may not be used. */
    CRYPTO_RAISE_REQUEST_INVALID,
    /** The data was protected by another key service than the one configured. */
    CRYPTO_KEY_SERVICE_MISMATCH,
    /** The ciphertext was changed, cut short, or does not belong with its context: authentication failed. */
    CRYPTO_CIPHERTEXT_INVALID,
    /** Not data of a format this library knows (wrong prefix, unknown version). */
    CRYPTO_FORMAT_UNKNOWN
}
