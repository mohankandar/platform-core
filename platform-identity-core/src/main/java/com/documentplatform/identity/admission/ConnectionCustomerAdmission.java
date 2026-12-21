package com.documentplatform.identity.admission;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.CONNECTION_NOT_UNIQUE;
import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.CONTEXT_UNAVAILABLE;
import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.POLICY_UNAVAILABLE;

/**
 * Admission scoped to the one customer whose ACTIVE login connection a verified token came through. A person reaches
 * only that customer's entities, and gets only that customer's platform grants, even when another customer grants a
 * group with the same name. A connection key that more than one customer's ACTIVE connection matches cannot say whose
 * person signed in, so it admits no one ({@code CONNECTION_NOT_UNIQUE}); a store that cannot be read refuses
 * ({@code POLICY_UNAVAILABLE}).
 *
 * <p>Built on {@link EntityMembershipResolver} and {@link PlatformGroupAuthorization}, which it leaves unchanged: with
 * one customer per connection, as the setup command and the login-connection screen make them, its answers are
 * theirs. The caller passes the issuer and the groups from a cryptographically verified token, never from the
 * request.
 */
public final class ConnectionCustomerAdmission {

    private final EntityMembershipResolver entities;
    private final PlatformGroupAuthorization platform;
    private final ConnectionCustomers customers;
    private final CustomerEntities customerEntities;
    private final String providerId;
    private final String audience;

    public ConnectionCustomerAdmission(EntityMembershipResolver entities, PlatformGroupAuthorization platform,
                                       ConnectionCustomers customers, CustomerEntities customerEntities,
                                       AdmissionSettings settings) {
        this.entities = Objects.requireNonNull(entities, "entities");
        this.platform = Objects.requireNonNull(platform, "platform");
        this.customers = Objects.requireNonNull(customers, "customers");
        this.customerEntities = Objects.requireNonNull(customerEntities, "customerEntities");
        this.providerId = Objects.requireNonNull(settings, "settings").providerId();
        this.audience = settings.audience();
    }

    /**
     * The customer (tenant ID) the verified issuer's ACTIVE connection belongs to, or {@code null} when no ACTIVE
     * connection matches.
     *
     * @throws IdentityAdmissionException {@code CONNECTION_NOT_UNIQUE} when more than one customer's connection
     *                                    matches, {@code POLICY_UNAVAILABLE} when the store cannot be read
     */
    public String customerOf(URI verifiedIssuer) {
        Set<String> found = customers.customersOf(key(verifiedIssuer));
        if (found == null) {
            throw new IdentityAdmissionException(POLICY_UNAVAILABLE, "The login connections could not be read");
        }
        if (found.size() > 1) {
            throw new IdentityAdmissionException(CONNECTION_NOT_UNIQUE,
                    "More than one customer's ACTIVE connection matches this login system");
        }
        return found.isEmpty() ? null : found.iterator().next();
    }

    /**
     * The entities the verified identity may enter and its roles in each, as {@link EntityMembershipResolver} gives
     * them, cut to the entities of the connection's customer. Empty when no ACTIVE connection matches.
     */
    public Map<EntityId, Set<String>> authorizedEntities(URI verifiedIssuer, Object authenticatedGroups) {
        String customer = customerOf(verifiedIssuer);
        if (customer == null) return Map.of();
        Set<EntityId> own = customerEntities.entitiesOf(customer);
        if (own == null) {
            throw new IdentityAdmissionException(POLICY_UNAVAILABLE, "The customer's entities could not be read");
        }
        Map<EntityId, Set<String>> admitted = new LinkedHashMap<>();
        entities.authorizedEntities(verifiedIssuer, authenticatedGroups).forEach((entity, roles) -> {
            if (own.contains(entity)) admitted.put(entity, roles);
        });
        return Map.copyOf(admitted);
    }

    /**
     * The verified identity's platform roles from the connection's customer's own platform grants. Empty when no
     * ACTIVE connection matches.
     */
    public Set<String> platformRoles(URI verifiedIssuer, Object authenticatedGroups) {
        if (customerOf(verifiedIssuer) == null) return Set.of();
        return platform.platformRoles(key(verifiedIssuer), authenticatedGroups);
    }

    private ConnectionKey key(URI verifiedIssuer) {
        if (verifiedIssuer == null || audience == null || audience.isBlank()) {
            throw new IdentityAdmissionException(CONTEXT_UNAVAILABLE, "No verified issuer, or no audience configured");
        }
        return new ConnectionKey(providerId, verifiedIssuer, audience);
    }
}
