package com.documentplatform.crypto.spring;

import com.documentplatform.crypto.CryptoError;
import com.documentplatform.crypto.versions.KeyVersionAudit;
import com.documentplatform.monitoring.DependencyCheck;
import com.documentplatform.monitoring.Verdict;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The daily {@code key-versions} check: DOWN with {@code CRYPTO_KEY_VERSION_CUT_OFF} when a key's lowest usable version
 * is above the oldest version a store still uses (that data no longer opens; most likely raised in Vault directly),
 * HAVING_PROBLEMS with {@code CRYPTO_KEY_VERSIONS_UNKNOWN} when a store cannot answer or holds items of unknown version,
 * else WORKING. The monitoring event of a DOWN is the alert. Reads only; never required at start-up.
 */
final class KeyVersionsCheck implements DependencyCheck {

    private final KeyVersionAudit audit;

    KeyVersionsCheck(KeyVersionAudit audit) {
        this.audit = audit;
    }

    @Override
    public String name() {
        return "key-versions";
    }

    @Override
    public Duration every() {
        return Duration.ofHours(24);
    }

    @Override
    public Duration timeout() {
        return Duration.ofMinutes(2);
    }

    @Override
    public Verdict check() {
        KeyVersionAudit.Result r = audit.run();
        if (r.findings().isEmpty()) {
            return Verdict.working();
        }
        KeyVersionAudit.Finding first = r.findings().get(0);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("store", first.store());
        details.put("findings", r.findings().size());
        return first.code() == CryptoError.CRYPTO_KEY_VERSION_CUT_OFF ? Verdict.down(first.code(), details)
                : Verdict.problems(first.code(), details);
    }
}
