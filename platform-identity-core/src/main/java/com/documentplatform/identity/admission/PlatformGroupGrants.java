package com.documentplatform.identity.admission;

import java.util.Map;
import java.util.Set;

/**
 * The server-side platform-wide grants of the customer whose ACTIVE login connection matches this key exactly
 * (provider ID, issuer, audience), as {@code external group -> platform role names}. Built in:
 * {@code PostgresIdentityLookup} and the identity testkit's in-memory lookup ({@code idn_platform_grant}, loaded by
 * the setup command from the role mapping file's {@code *} rows).
 *
 * <p>Implementations guarantee: only grants recorded for this issuer and product under an ACTIVE connection; group
 * names exactly as the login system sends them; an empty map for a blank provider ID or audience, or when no
 * connection matches; {@code null} when the store could not be read, or when more than one customer's connection
 * matches with platform grants (the library then refuses).
 *
 * <p>SPI: implemented by stores ({@code PostgresIdentityLookup}, the identity testkit); apps call
 * {@link PlatformGroupAuthorization}.
 */
@FunctionalInterface
public interface PlatformGroupGrants {
    Map<String, Set<String>> activePlatformGrants(ConnectionKey key);

    /**
     * The platform-wide grants of one customer only (its ACTIVE connection for this key), for an installation behind
     * a login hub, where every customer shares one key ({@link CustomerFirstAdmission}). Built in: the Postgres and
     * in-memory lookups. A store without it refuses, so the grants of several customers are never merged.
     *
     * @return {@code external group -> platform role names}; empty when none; {@code null} when the store cannot be
     *         read
     * @throws IdentityAdmissionException {@code POLICY_UNAVAILABLE} when the store does not offer this
     */
    default Map<String, Set<String>> activePlatformGrants(ConnectionKey key, String tenantId) {
        throw new IdentityAdmissionException(IdentityAdmissionException.Reason.POLICY_UNAVAILABLE,
                "The platform grants of one customer cannot be read from this store");
    }
}
