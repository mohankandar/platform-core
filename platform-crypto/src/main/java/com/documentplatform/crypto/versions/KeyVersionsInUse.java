package com.documentplatform.crypto.versions;

import com.documentplatform.crypto.KeyScope;

import java.util.List;
import java.util.Objects;

/**
 * One store of sealed data (case fields, certificates, the app's own tables) saying which key versions it still uses, so
 * nobody switches off a version that stored data needs. The app supplies one per store of its own.
 */
public interface KeyVersionsInUse {

    /** A short name for the store, shown in refusals and checks, for example {@code case-fields}. Never data. */
    String name();

    /**
     * The oldest version in use per key. Throws when the store cannot answer; the caller names the store.
     */
    Report report();

    /** What a store holds: per key, its oldest version and how many items use that version or a newer one. */
    record Report(List<InUse> keys, long unknown) {
        public Report {
            keys = List.copyOf(keys);
            if (unknown < 0) {
                throw new IllegalArgumentException("unknown must not be negative");
            }
        }

        /** A store that holds nothing sealed. */
        public static Report empty() {
            return new Report(List.of(), 0);
        }
    }

    /**
     * Items under {@code key} whose oldest version is {@code oldestVersion}; {@code count} is how many items use that
     * oldest version (what must be rewrapped before it can be switched off).
     */
    record InUse(KeyScope key, int oldestVersion, long count) {
        public InUse {
            Objects.requireNonNull(key, "key");
            if (oldestVersion < 1 || count < 0) {
                throw new IllegalArgumentException("oldest version " + oldestVersion + ", count " + count);
            }
        }
    }
}
