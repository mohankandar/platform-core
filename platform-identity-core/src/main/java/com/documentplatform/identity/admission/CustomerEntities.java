package com.documentplatform.identity.admission;

import java.util.Set;

/**
 * Implemented by the product: the ACTIVE entities of one customer.
 *
 * <p>The product must guarantee: only that customer's entities, and only ACTIVE ones; an empty set for a customer
 * with none; {@code null} only when the store could not be read (the library then refuses).
 *
 * <p>SPI: implemented by stores ({@code PostgresIdentityLookup}, the identity testkit, or the app's own);
 * apps call {@link ConnectionCustomerAdmission}.
 */
@FunctionalInterface
public interface CustomerEntities {

    Set<EntityId> entitiesOf(String tenantId);
}
