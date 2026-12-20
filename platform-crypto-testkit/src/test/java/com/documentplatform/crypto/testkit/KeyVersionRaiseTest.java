package com.documentplatform.crypto.testkit;

import com.documentplatform.crypto.CryptoError;
import com.documentplatform.crypto.CryptoException;
import com.documentplatform.crypto.CustomerId;
import com.documentplatform.crypto.KeyScope;
import com.documentplatform.crypto.versions.KeyVersionAudit;
import com.documentplatform.crypto.versions.KeyVersionRaise;
import com.documentplatform.crypto.versions.KeyVersionsInUse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Raising the lowest usable key version only when nothing older is in use and every backup from before has expired. */
class KeyVersionRaiseTest {

    static final CustomerId C = CustomerId.of(UUID.randomUUID());
    static final UUID A = UUID.randomUUID();
    static final KeyScope CUSTOMER = KeyScope.customer(C);
    static final KeyScope EA = KeyScope.entity(C, A);
    static final Clock NOW = Clock.fixed(Instant.parse("2026-12-20T12:00:00Z"), ZoneOffset.UTC);

    private final InMemoryKeyService keys = new InMemoryKeyService();
    private final List<KeyVersionsInUse.InUse> fieldsInUse = new ArrayList<>();
    private long fieldsUnknown;
    private boolean fieldsDown;

    private final KeyVersionsInUse fields = new KeyVersionsInUse() {
        @Override
        public String name() {
            return "case-fields";
        }

        @Override
        public KeyVersionsInUse.Report report() {
            if (fieldsDown) {
                throw new IllegalStateException("store down");
            }
            return new KeyVersionsInUse.Report(List.copyOf(fieldsInUse), fieldsUnknown);
        }
    };

    @BeforeEach
    void keys() {
        keys.createKeys(C);
        keys.createKeys(EA);
        keys.rotate(CUSTOMER);
        keys.rotate(CUSTOMER); // the customer's key at version 3
    }

    private KeyVersionRaise raise() {
        return new KeyVersionRaise(keys, List.of(fields), NOW);
    }

    private static final LocalDate LONG_AGO = LocalDate.parse("2026-10-01");

    @Test
    void raisesWhenNothingOlderIsInUseAndTheBackupsHaveExpired() {
        fieldsInUse.add(new KeyVersionsInUse.InUse(CUSTOMER, 3, 10));
        KeyVersionRaise.Plan plan = raise().plan(CUSTOMER, 3, LONG_AGO, 35);
        assertTrue(plan.refusals().isEmpty(), plan.toString());
        assertEquals(1, plan.from());
        assertEquals(3, plan.to());
        raise().apply(plan);
        assertEquals(3, keys.wrappingKey(CUSTOMER).lowestUsable());
    }

    @Test
    void refusedWhileAStoreHoldsAnOlderVersionNamingTheStoreAndTheCount() {
        fieldsInUse.add(new KeyVersionsInUse.InUse(CUSTOMER, 2, 7));
        KeyVersionRaise.Plan plan = raise().plan(CUSTOMER, 3, LONG_AGO, 35);
        assertEquals(List.of(CryptoError.CRYPTO_KEY_VERSION_IN_USE), plan.codes());
        assertTrue(plan.refusals().get(0).contains("case-fields"), plan.toString());
        assertTrue(plan.refusals().get(0).contains("7"), plan.toString());
        CryptoException e = assertThrows(CryptoException.class, () -> raise().apply(plan));
        assertEquals(CryptoError.CRYPTO_KEY_VERSION_IN_USE, e.code());
        assertEquals(1, keys.wrappingKey(CUSTOMER).lowestUsable());
    }

    @Test
    void anotherKeysOldVersionDoesNotCount() {
        fieldsInUse.add(new KeyVersionsInUse.InUse(EA, 1, 5));
        fieldsInUse.add(new KeyVersionsInUse.InUse(CUSTOMER, 3, 1));
        assertTrue(raise().plan(CUSTOMER, 3, LONG_AGO, 35).refusals().isEmpty());
    }

    @Test
    void refusedWhileItemsOfUnknownVersionRemainOrAStoreCannotAnswer() {
        fieldsUnknown = 4;
        assertEquals(List.of(CryptoError.CRYPTO_KEY_VERSIONS_UNKNOWN), raise().plan(CUSTOMER, 2, LONG_AGO, 35).codes());
        fieldsUnknown = 0;
        fieldsDown = true;
        KeyVersionRaise.Plan plan = raise().plan(CUSTOMER, 2, LONG_AGO, 35);
        assertEquals(List.of(CryptoError.CRYPTO_KEY_VERSIONS_UNKNOWN), plan.codes());
        assertTrue(plan.refusals().get(0).contains("case-fields"), plan.toString());
    }

    @Test
    void refusedInsideTheBackupRetention() {
        LocalDate rewrapped = LocalDate.parse("2026-11-20"); // 30 days before now
        assertEquals(List.of(CryptoError.CRYPTO_RAISE_INSIDE_BACKUP_RETENTION),
                raise().plan(CUSTOMER, 3, rewrapped, 35).codes());
        assertTrue(raise().plan(CUSTOMER, 3, rewrapped, 30).refusals().isEmpty());
    }

    @Test
    void neverLowersNeverAboveTheLatestAndOnlyAKnownRetention() {
        keys.setLowestUsable(C, 2);
        assertEquals(List.of(CryptoError.CRYPTO_RAISE_REQUEST_INVALID), raise().plan(CUSTOMER, 1, LONG_AGO, 35).codes());
        assertEquals(List.of(CryptoError.CRYPTO_RAISE_REQUEST_INVALID), raise().plan(CUSTOMER, 2, LONG_AGO, 35).codes());
        assertEquals(List.of(CryptoError.CRYPTO_RAISE_REQUEST_INVALID), raise().plan(CUSTOMER, 4, LONG_AGO, 35).codes());
        assertEquals(List.of(CryptoError.CRYPTO_RAISE_REQUEST_INVALID), raise().plan(CUSTOMER, 3, LONG_AGO, 29).codes());
        assertEquals(List.of(CryptoError.CRYPTO_RAISE_REQUEST_INVALID), raise().plan(CUSTOMER, 3, LONG_AGO, 91).codes());
        assertEquals(List.of(CryptoError.CRYPTO_RAISE_REQUEST_INVALID),
                raise().plan(CUSTOMER, 3, LocalDate.parse("2026-12-21"), 35).codes(), "a rewrap date in the future");
    }

    @Test
    void anEntityKeyIsRaisedOnItsOwn() {
        keys.rotate(EA);
        raise().apply(raise().plan(EA, 2, LONG_AGO, 35));
        assertEquals(2, keys.wrappingKey(EA).lowestUsable());
        assertEquals(1, keys.wrappingKey(CUSTOMER).lowestUsable());
    }

    @Test
    void applyChecksAgainSoAnItemWrittenAfterThePlanStillStopsIt() {
        KeyVersionRaise.Plan plan = raise().plan(CUSTOMER, 3, LONG_AGO, 35);
        assertTrue(plan.refusals().isEmpty());
        fieldsInUse.add(new KeyVersionsInUse.InUse(CUSTOMER, 2, 1));
        assertThrows(CryptoException.class, () -> raise().apply(plan));
        assertEquals(1, keys.wrappingKey(CUSTOMER).lowestUsable());
    }

    // The daily check.

    @Test
    void theAuditIsDownWhenStoredDataNoLongerOpens() {
        fieldsInUse.add(new KeyVersionsInUse.InUse(CUSTOMER, 2, 3));
        keys.setLowestUsable(C, 3); // raised in Vault directly, past what is in use
        KeyVersionAudit.Result r = new KeyVersionAudit(keys, List.of(fields)).run();
        assertEquals(CryptoError.CRYPTO_KEY_VERSION_CUT_OFF, r.worst().orElseThrow());
        assertEquals("case-fields", r.findings().get(0).store(), r.toString());
    }

    @Test
    void theAuditWarnsOnUnknownItemsAndOnAStoreThatCannotAnswer() {
        fieldsUnknown = 2;
        assertEquals(CryptoError.CRYPTO_KEY_VERSIONS_UNKNOWN,
                new KeyVersionAudit(keys, List.of(fields)).run().worst().orElseThrow());
        fieldsUnknown = 0;
        fieldsDown = true;
        assertEquals(CryptoError.CRYPTO_KEY_VERSIONS_UNKNOWN,
                new KeyVersionAudit(keys, List.of(fields)).run().worst().orElseThrow());
    }

    @Test
    void theAuditIsQuietWhenEverythingInUseStillOpens() {
        fieldsInUse.add(new KeyVersionsInUse.InUse(CUSTOMER, 1, 3));
        fieldsInUse.add(new KeyVersionsInUse.InUse(EA, 1, 3));
        KeyVersionAudit.Result r = new KeyVersionAudit(keys, List.of(fields)).run();
        assertTrue(r.worst().isEmpty(), r.toString());
    }
}
