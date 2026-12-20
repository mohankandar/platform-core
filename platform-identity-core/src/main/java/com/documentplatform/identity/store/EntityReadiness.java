package com.documentplatform.identity.store;

import java.util.Optional;
import java.util.UUID;

/**
 * Whether an entity may be activated or resumed now, asked by {@link SlotActivation} after the licence rule. Another
 * module supplies it, so identity needs no dependency on it: platform-crypto-spring supplies one that, with entity keys
 * switched on, refuses an entity whose key the set-up step has not made yet. Read only; it changes nothing.
 */
@FunctionalInterface
public interface EntityReadiness {

    /** Every entity is ready: the behaviour without a hook. */
    EntityReadiness ALWAYS = entity -> Optional.empty();

    /**
     * Why the entity cannot be used yet (a neutral text that starts with its code and says what IT does; never a key
     * or a secret), or empty when it can.
     */
    Optional<String> notReady(UUID entity);
}
