package com.documentplatform.identity.admission;

import java.util.Set;

/**
 * Implemented by the product: the customers (tenant IDs) whose ACTIVE login connection for the product matches this
 * key exactly (provider ID, issuer, audience).
 *
 * <p>The product must guarantee: an empty set for a blank provider ID or audience, or when no connection matches;
 * {@code null} only when the store could not be read (the library then refuses). More than one customer means the
 * key cannot say whose person signed in, and {@link ConnectionCustomerAdmission} refuses.
 *
 * <p>SPI: implemented by stores ({@code PostgresIdentityLookup}, the identity testkit, or the app's own);
 * apps call {@link ConnectionCustomerAdmission}.
 */
@FunctionalInterface
public interface ConnectionCustomers {

    Set<String> customersOf(ConnectionKey key);
}
