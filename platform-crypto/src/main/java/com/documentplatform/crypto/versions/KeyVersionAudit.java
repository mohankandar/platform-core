package com.documentplatform.crypto.versions;

import com.documentplatform.crypto.CryptoError;
import com.documentplatform.crypto.CryptoException;
import com.documentplatform.crypto.KeyService;
import com.documentplatform.errors.HasPlatformCode;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The daily check: for every key in use, is its lowest usable version still at or below the oldest version stored data
 * needs? A version switched off past it (in Vault directly, say) means that data no longer opens:
 * {@link CryptoError#CRYPTO_KEY_VERSION_CUT_OFF}. A store that cannot answer, or holds items of unknown version, is
 * {@link CryptoError#CRYPTO_KEY_VERSIONS_UNKNOWN}. Reads only.
 */
public final class KeyVersionAudit {

    private final KeyService keys;
    private final List<KeyVersionsInUse> stores;

    public KeyVersionAudit(KeyService keys, List<KeyVersionsInUse> stores) {
        this.keys = Objects.requireNonNull(keys, "keys");
        this.stores = List.copyOf(stores);
    }

    public Result run() {
        List<String> cutOff = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (KeyVersionsInUse store : stores) {
            KeyVersionsInUse.Report report;
            try {
                report = store.report();
            } catch (RuntimeException e) {
                unknown.add(store.name() + ": could not answer (" + reason(e) + ")");
                continue;
            }
            if (report.unknown() > 0) {
                unknown.add(store.name() + ": " + report.unknown() + " items of unknown key version");
            }
            for (KeyVersionsInUse.InUse in : report.keys()) {
                int lowest;
                try {
                    lowest = keys.wrappingKey(in.key()).lowestUsable();
                } catch (CryptoException e) {
                    unknown.add(store.name() + ": key " + in.key() + " could not be read (" + e.code() + ")");
                    continue;
                }
                if (lowest > in.oldestVersion()) {
                    cutOff.add(store.name() + ": " + in.count() + " items under version " + in.oldestVersion()
                            + " of key " + in.key() + ", whose lowest usable version is " + lowest);
                }
            }
        }
        List<String> findings = new ArrayList<>(cutOff);
        findings.addAll(unknown);
        CryptoError worst = !cutOff.isEmpty() ? CryptoError.CRYPTO_KEY_VERSION_CUT_OFF
                : !unknown.isEmpty() ? CryptoError.CRYPTO_KEY_VERSIONS_UNKNOWN : null;
        return new Result(Optional.ofNullable(worst), findings);
    }

    /** A code when there is one, else the exception's type: never its message, which a store may fill with data. */
    static String reason(RuntimeException e) {
        return e instanceof HasPlatformCode h && h.platformCode() != null ? h.platformCode().code()
                : e.getClass().getSimpleName();
    }

    /** The worst finding's code (empty when all is well) and one line per finding: stores, keys, versions, counts. */
    public record Result(Optional<CryptoError> worst, List<String> findings) {
        public Result {
            findings = List.copyOf(findings);
        }
    }
}
