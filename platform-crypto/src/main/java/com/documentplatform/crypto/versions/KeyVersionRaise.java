package com.documentplatform.crypto.versions;

import com.documentplatform.crypto.CryptoError;
import com.documentplatform.crypto.CryptoException;
import com.documentplatform.crypto.KeyScope;
import com.documentplatform.crypto.KeyService;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Raising a wrapping key's lowest usable version (Vault: {@code min_decryption_version}), the one way the platform
 * switches old versions off. It refuses while any store still holds data under an older version of that key or items of
 * unknown version, and until every database backup from before the last full rewrap has expired: those backups hold the
 * old wrapped keys. It never lowers a version and never goes above the latest. The app wraps it as its own command,
 * because only the app knows all its stores; the key service given here logs in with the raise policy.
 */
public final class KeyVersionRaise {

    /** The backup retention range, the same as the erase log's. */
    public static final int MIN_RETENTION_DAYS = 30;
    public static final int MAX_RETENTION_DAYS = 90;

    private final KeyService keys;
    private final List<KeyVersionsInUse> stores;
    private final Clock clock;

    public KeyVersionRaise(KeyService keys, List<KeyVersionsInUse> stores, Clock clock) {
        this.keys = Objects.requireNonNull(keys, "keys");
        this.stores = List.copyOf(stores);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * What raising {@code key} to {@code version} would do, and what stops it. Reads only.
     *
     * @param lastFullRewrap the day the app's last complete rewrap of this key's data ended
     * @param backupRetentionDays how long the installation keeps database backups, 30 to 90 days
     */
    public Plan plan(KeyScope key, int version, LocalDate lastFullRewrap, int backupRetentionDays) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(lastFullRewrap, "lastFullRewrap");
        KeyService.KeyVersions now = keys.wrappingKey(key);
        LocalDate today = LocalDate.now(clock);
        List<String> invalid = new ArrayList<>();
        if (version <= now.lowestUsable()) {
            invalid.add("version " + version + " is not above today's lowest usable version " + now.lowestUsable());
        }
        if (version > now.latest()) {
            invalid.add("version " + version + " is above the latest version " + now.latest());
        }
        if (backupRetentionDays < MIN_RETENTION_DAYS || backupRetentionDays > MAX_RETENTION_DAYS) {
            invalid.add("a backup retention of " + backupRetentionDays + " days is outside " + MIN_RETENTION_DAYS
                    + " to " + MAX_RETENTION_DAYS);
        }
        if (lastFullRewrap.isAfter(today)) {
            invalid.add("the rewrap date " + lastFullRewrap + " is after today");
        }
        if (!invalid.isEmpty()) {
            return new Plan(key, now.lowestUsable(), version, lastFullRewrap, backupRetentionDays,
                    List.of(new Refusal(CryptoError.CRYPTO_RAISE_REQUEST_INVALID, String.join("; ", invalid))));
        }
        List<Refusal> refusals = new ArrayList<>();
        for (KeyVersionsInUse store : stores) {
            KeyVersionsInUse.Report report;
            try {
                report = store.report();
            } catch (RuntimeException e) {
                refusals.add(new Refusal(CryptoError.CRYPTO_KEY_VERSIONS_UNKNOWN,
                        store.name() + " could not answer (" + KeyVersionAudit.reason(e) + ")"));
                continue;
            }
            if (report.unknown() > 0) {
                refusals.add(new Refusal(CryptoError.CRYPTO_KEY_VERSIONS_UNKNOWN,
                        store.name() + " holds " + report.unknown() + " items of unknown key version"));
            }
            for (KeyVersionsInUse.InUse in : report.keys()) {
                if (in.key().equals(key) && in.oldestVersion() < version) {
                    refusals.add(new Refusal(CryptoError.CRYPTO_KEY_VERSION_IN_USE, store.name() + " holds "
                            + in.count() + " items under version " + in.oldestVersion() + " of key " + key));
                }
            }
        }
        LocalDate allowedFrom = lastFullRewrap.plusDays(backupRetentionDays);
        if (today.isBefore(allowedFrom)) {
            refusals.add(new Refusal(CryptoError.CRYPTO_RAISE_INSIDE_BACKUP_RETENTION,
                    "backups from before the rewrap of " + lastFullRewrap + " are kept until " + allowedFrom
                            + "; raising is allowed from that day"));
        }
        return new Plan(key, now.lowestUsable(), version, lastFullRewrap, backupRetentionDays, refusals);
    }

    /**
     * Raises the key as planned, after checking everything again (data written since the plan counts).
     *
     * @throws CryptoException with the first refusal's code when anything stops it; nothing is changed then
     */
    public void apply(Plan plan, LocalDate lastFullRewrap, int backupRetentionDays) {
        Plan again = plan(plan.key(), plan.to(), lastFullRewrap, backupRetentionDays);
        if (!again.refusals.isEmpty()) {
            Refusal first = again.refusals.get(0);
            throw new CryptoException(first.code(), first.reason());
        }
        keys.raiseLowestUsable(plan.key(), plan.to());
    }

    /** {@link #apply(Plan, LocalDate, int)} with the plan's own rewrap date and retention. */
    public void apply(Plan plan) {
        apply(plan, plan.lastFullRewrap, plan.backupRetentionDays);
    }

    /** One reason the raise may not go ahead. Stores, keys, versions, counts and dates only. */
    public record Refusal(CryptoError code, String reason) {
        public Refusal {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(reason, "reason");
        }

        @Override
        public String toString() {
            return code + ": " + reason;
        }
    }

    /** A planned raise: the key, from its lowest usable version today to the new one, and what stops it. */
    public static final class Plan {
        private final KeyScope key;
        private final int from;
        private final int to;
        private final List<Refusal> refusals;
        private final LocalDate lastFullRewrap;
        private final int backupRetentionDays;

        Plan(KeyScope key, int from, int to, LocalDate lastFullRewrap, int backupRetentionDays, List<Refusal> refusals) {
            this.key = key;
            this.from = from;
            this.to = to;
            this.lastFullRewrap = lastFullRewrap;
            this.backupRetentionDays = backupRetentionDays;
            this.refusals = List.copyOf(refusals);
        }

        public KeyScope key() {
            return key;
        }

        public int from() {
            return from;
        }

        public int to() {
            return to;
        }

        /** Each refusal as a line: the code, then the store or reason. Empty when the raise may go ahead. */
        public List<String> refusals() {
            return refusals.stream().map(Refusal::toString).toList();
        }

        /** The codes of the refusals, in order, without repeats. */
        public List<CryptoError> codes() {
            return refusals.stream().map(Refusal::code).distinct().toList();
        }

        @Override
        public String toString() {
            return "raise " + key + " from " + from + " to " + to + (refusals.isEmpty() ? ": allowed" : ": " + refusals);
        }
    }
}
