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
        List<Finding> cutOff = new ArrayList<>();
        List<Finding> unknown = new ArrayList<>();
        for (KeyVersionsInUse store : stores) {
            KeyVersionsInUse.Report report;
            try {
                report = store.report();
            } catch (RuntimeException e) {
                unknown.add(new Finding(CryptoError.CRYPTO_KEY_VERSIONS_UNKNOWN, store.name(),
                        store.name() + ": could not answer (" + reason(e) + ")"));
                continue;
            }
            if (report.unknown() > 0) {
                unknown.add(new Finding(CryptoError.CRYPTO_KEY_VERSIONS_UNKNOWN, store.name(),
                        store.name() + ": " + report.unknown() + " items of unknown key version"));
            }
            for (KeyVersionsInUse.InUse in : report.keys()) {
                int lowest;
                try {
                    lowest = keys.wrappingKey(in.key()).lowestUsable();
                } catch (CryptoException e) {
                    unknown.add(new Finding(CryptoError.CRYPTO_KEY_VERSIONS_UNKNOWN, store.name(),
                            store.name() + ": key " + in.key() + " could not be read (" + e.code() + ")"));
                    continue;
                }
                if (lowest > in.oldestVersion()) {
                    cutOff.add(new Finding(CryptoError.CRYPTO_KEY_VERSION_CUT_OFF, store.name(), store.name() + ": "
                            + in.count() + " items under version " + in.oldestVersion() + " of key " + in.key()
                            + ", whose lowest usable version is " + lowest));
                }
            }
        }
        List<Finding> findings = new ArrayList<>(cutOff);
        findings.addAll(unknown);
        return new Result(findings);
    }

    /** A code when there is one, else the exception's type: never its message, which a store may fill with data. */
    static String reason(RuntimeException e) {
        return e instanceof HasPlatformCode h && h.platformCode() != null ? h.platformCode().code()
                : e.getClass().getSimpleName();
    }

    /** One finding: its code, the store, and a line with keys, versions and counts only. */
    public record Finding(CryptoError code, String store, String text) {
        @Override
        public String toString() {
            return code + " " + text;
        }
    }

    /** The findings, worst first (cut off before unknown); none when all is well. */
    public record Result(List<Finding> findings) {
        public Result {
            findings = List.copyOf(findings);
        }

        /** The worst finding's code; empty when all is well. */
        public Optional<CryptoError> worst() {
            return findings.stream().map(Finding::code).findFirst();
        }
    }
}
