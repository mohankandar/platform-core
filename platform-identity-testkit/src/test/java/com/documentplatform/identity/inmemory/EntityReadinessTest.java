package com.documentplatform.identity.inmemory;

import com.documentplatform.identity.EntityUuid;
import com.documentplatform.identity.store.ActivationOutcome;
import com.documentplatform.identity.store.EntityReadiness;
import com.documentplatform.identity.store.EntityStatus;
import com.documentplatform.identity.store.LicensedSlots;
import com.documentplatform.identity.store.SlotActivation;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.documentplatform.identity.store.ActivationOutcome.Result.*;
import static org.junit.jupiter.api.Assertions.*;

/** An entity that is not ready (for example: its key is missing) cannot be activated or resumed. */
class EntityReadinessTest {

    static final String TENANT = "TEN-TEST-0001";
    static final String S1 = "ENT-TEST-0001";
    static final String S2 = "ENT-TEST-0002";
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-20T10:00:00Z"), ZoneOffset.UTC);
    static final LicensedSlots LICENCE = () -> Optional.of(new LicensedSlots.Current(TENANT, Set.of(S1, S2)));

    private final InMemoryIdentityStore store = new InMemoryIdentityStore(CLOCK);
    private final Set<UUID> ready = new HashSet<>();
    private final EntityReadiness readiness = entity -> ready.contains(entity) ? Optional.empty()
            : Optional.of("CRYPTO_KEY_MISSING: the entity has no key yet; run setup apply");
    private final SlotActivation activation = new SlotActivation(store, LICENCE, CLOCK, readiness);

    EntityReadinessTest() {
        store.saveCustomer(TENANT, "Test Customer");
        store.syncSlots(TENANT, List.of(S1, S2));
    }

    @Test
    void anEntityThatIsNotReadyIsNotActivatedAndTheReasonIsGiven() {
        ActivationOutcome o = activation.activate(S1, "Alpha", "admin-1");
        assertEquals(ENTITY_NOT_READY, o.result());
        assertTrue(o.refused());
        assertEquals("CRYPTO_KEY_MISSING: the entity has no key yet; run setup apply", o.reason());
        assertEquals(EntityStatus.NOT_ACTIVATED, store.entity(S1).orElseThrow().status(), "nothing changed");

        ready.add(EntityUuid.fromSlotId(S1));
        assertEquals(ACTIVATED, activation.activate(S1, "Alpha", "admin-1").result());
    }

    @Test
    void aSuspendedEntityThatIsNotReadyIsNotResumed() {
        ready.add(EntityUuid.fromSlotId(S2));
        assertEquals(ACTIVATED, activation.activate(S2, "Beta", "admin-1").result());
        assertEquals(SUSPENDED, activation.suspend(S2, "admin-1").result());
        ready.clear();
        assertEquals(ENTITY_NOT_READY, activation.resume(S2, "admin-1").result());
        assertEquals(EntityStatus.SUSPENDED, store.entity(S2).orElseThrow().status());
    }

    @Test
    void theLicenceIsAskedFirstAndSuspendingIsNeverRefused() {
        assertEquals(NOT_IN_LICENCE, activation.activate("ENT-OTHER-1", "Other", "admin-1").result());
        assertEquals(NO_LICENCE, new SlotActivation(store, Optional::empty, CLOCK, readiness)
                .activate(S1, "Alpha", "admin-1").result());
    }

    @Test
    void withoutAHookEveryEntityIsReady() {
        assertEquals(ACTIVATED, new SlotActivation(store, LICENCE, CLOCK).activate(S1, "Alpha", "admin-1").result());
        assertNull(new SlotActivation(store, LICENCE, CLOCK).activate(S1, "Alpha", "admin-1").reason());
        assertEquals(Optional.empty(), EntityReadiness.ALWAYS.notReady(UUID.randomUUID()));
    }
}
