package com.documentplatform.identity.admission;

import java.util.Set;

/**
 * The entities of one customer (any status: admission keeps requiring an ACTIVE entity with an ACTIVE connection).
 * Built in: {@code PostgresCustomerEntities} ({@code idn_entity}) and the identity testkit's in-memory lookup.
 */
@FunctionalInterface
public interface CustomerEntities {

    /** @return the customer's entities; empty for an unknown customer; {@code null} when the store cannot be read */
    Set<EntityId> entitiesOf(String tenantId);
}
