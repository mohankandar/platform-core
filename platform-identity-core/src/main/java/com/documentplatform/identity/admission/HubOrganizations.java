package com.documentplatform.identity.admission;

import java.util.Optional;

/**
 * The product's registry of login-hub organizations ({@link HubOrganization}), for the hub this connection key names.
 * Built in: {@code PostgresHubOrganizations} ({@code idn_hub_organization}, written by the setup command) and the
 * identity testkit's in-memory lookup.
 *
 * <p>Implementations guarantee: only rows of this product and of the key's issuer; the alias matched exactly as
 * stored; nothing from the request.
 */
@FunctionalInterface
public interface HubOrganizations {

    /**
     * @return the organization with this alias; empty when the registry has none; {@code null} when the registry
     *         cannot be read
     */
    Optional<HubOrganization> find(ConnectionKey key, String alias);
}
