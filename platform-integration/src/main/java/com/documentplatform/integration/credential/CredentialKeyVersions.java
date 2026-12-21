package com.documentplatform.integration.credential;

import com.documentplatform.crypto.KeyScope;
import com.documentplatform.crypto.envelope.ValueCipher;
import com.documentplatform.crypto.versions.KeyVersionsInUse;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Which key versions the uploaded client certificates still use ({@code integration-certificates}): their private keys
 * are sealed with platform-crypto's {@link ValueCipher}, and a sealed certificate is never rewrapped, only replaced by a
 * new upload. Reads the CURRENT and NEXT certificates (a retired one has dropped its sealed key) and the version in
 * each sealed value; opens nothing. For the daily key versions check and the raise of a key's lowest version.
 */
public final class CredentialKeyVersions implements KeyVersionsInUse {

    private final CredentialStore store;
    private final ValueCipher cipher;

    public CredentialKeyVersions(CredentialStore store, ValueCipher cipher) {
        this.store = Objects.requireNonNull(store, "store");
        this.cipher = Objects.requireNonNull(cipher, "cipher");
    }

    @Override
    public String name() {
        return "integration-certificates";
    }

    @Override
    public Report report() {
        Map<KeyScope, int[]> oldest = new LinkedHashMap<>(); // per key: {oldest version, items at that version}
        for (StoredCredential c : store.active()) {
            if (c.sealed() == null) {
                continue;
            }
            KeyScope key = ValueCipher.keyOf(c.sealed());
            int version = cipher.keyVersion(c.sealed());
            int[] o = oldest.get(key);
            if (o == null || version < o[0]) {
                oldest.put(key, new int[]{version, 1});
            } else if (version == o[0]) {
                o[1]++;
            }
        }
        List<InUse> keys = oldest.entrySet().stream()
                .map(e -> new InUse(e.getKey(), e.getValue()[0], e.getValue()[1])).toList();
        return new Report(keys, 0);
    }
}
