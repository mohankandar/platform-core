package com.documentplatform.crypto.spring;

import com.documentplatform.crypto.CryptoError;

/** Entity keys are switched on, but the app cannot use them: it does not start. Names slots and codes only. */
final class EntityKeysStartupException extends IllegalStateException
        implements com.documentplatform.errors.HasPlatformCode {

    private final CryptoError code;

    EntityKeysStartupException(CryptoError code, String message) {
        super(code.name() + ": " + message);
        this.code = code;
    }

    @Override
    public com.documentplatform.errors.PlatformCode platformCode() {
        return code;
    }
}
