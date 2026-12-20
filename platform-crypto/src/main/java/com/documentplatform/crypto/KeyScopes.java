package com.documentplatform.crypto;

import java.util.Objects;
import java.util.UUID;

/**
 * Which key new data of an entity goes under: the installation's choice, from {@code platform.crypto.entity-keys.enabled}
 * (platform-crypto-spring) or the app's own setting. Reading is not affected: data under the customer's key that was
 * not moved yet opens with either choice.
 */
@FunctionalInterface
public interface KeyScopes {

    /** The scope for new data of the entity, and the target of a move. */
    KeyScope forEntity(CustomerId customer, UUID entity);

    /** Everything under the customer's own key, as before entity keys (the default). */
    static KeyScopes customerOnly() {
        return (customer, entity) -> KeyScope.customer(Objects.requireNonNull(customer, "customer"));
    }

    /** Each entity's data under its own key. */
    static KeyScopes perEntity() {
        return KeyScope::entity;
    }
}
