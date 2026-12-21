package com.documentplatform.identity.admission;

import java.net.URI;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.CONTEXT_UNAVAILABLE;
import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.GROUPS_NOT_A_COLLECTION;
import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.ORGANIZATION_MISSING;
import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.ORGANIZATION_NOT_UNIQUE;
import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.ORGANIZATION_UNKNOWN;
import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.POLICY_UNAVAILABLE;

/**
 * Admission for an installation whose one login system is a login hub, where every customer shares one connection
 * key (design note sign-in, item 4). The verified token's organization claim decides the customer first, through the
 * product's own registry ({@link HubOrganizations}); only then do groups count, and only within that customer:
 * <ul>
 *   <li>the claim must be a list of exactly one non-blank alias the registry knows;</li>
 *   <li>a {@link HubOrganization.Kind#CUSTOMER} organization: {@link EntityMembershipResolver}'s entities cut to that
 *       customer's own ({@link CustomerEntities}); never a platform role;</li>
 *   <li>the {@link HubOrganization.Kind#STAFF} organization: no customer's entity; platform roles from the staff
 *       customer's own platform grants only ({@link PlatformGroupGrants#activePlatformGrants(ConnectionKey, String)}),
 *       with the same role checks as {@link PlatformGroupAuthorization}.</li>
 * </ul>
 * An installation signed in directly by a customer's own login system keeps {@link EntityMembershipResolver} and
 * {@link PlatformGroupAuthorization} as they are. No refusal repeats the claim's value or a group name.
 */
public final class CustomerFirstAdmission {

    /** The claim the hub names the organization in, unless the app configures another. */
    public static final String DEFAULT_ORGANIZATION_CLAIM = "organization";

    private final EntityMembershipResolver entities;
    private final EntityRoleCatalog roles;
    private final PlatformGroupGrants platformGrants;
    private final HubOrganizations organizations;
    private final CustomerEntities customerEntities;
    private final String providerId;
    private final String audience;

    public CustomerFirstAdmission(EntityGroupGrants grants, ActiveEntityCandidates candidates,
                                  PlatformGroupGrants platformGrants, HubOrganizations organizations,
                                  CustomerEntities customerEntities, EntityRoleCatalog roles,
                                  AdmissionSettings settings) {
        this.roles = Objects.requireNonNull(roles, "roles");
        this.entities = new EntityMembershipResolver(grants, candidates, roles, settings);
        this.platformGrants = Objects.requireNonNull(platformGrants, "platformGrants");
        this.organizations = Objects.requireNonNull(organizations, "organizations");
        this.customerEntities = Objects.requireNonNull(customerEntities, "customerEntities");
        this.providerId = settings.providerId();
        this.audience = settings.audience();
    }

    /**
     * The organization the verified token names, from the product's registry.
     *
     * @param verifiedIssuer    the verified token's issuer
     * @param organizationClaim the verified token's organization claim, as it came (a list)
     * @throws IdentityAdmissionException {@code ORGANIZATION_MISSING}, {@code ORGANIZATION_NOT_UNIQUE},
     *                                    {@code ORGANIZATION_UNKNOWN}, or {@code POLICY_UNAVAILABLE} when the registry
     *                                    cannot be read
     */
    public HubOrganization organization(URI verifiedIssuer, Object organizationClaim) {
        ConnectionKey key = key(verifiedIssuer);
        if (!(organizationClaim instanceof Collection<?> names) || names.isEmpty()) {
            throw new IdentityAdmissionException(ORGANIZATION_MISSING,
                    "The verified token names no organization as a list");
        }
        if (names.size() > 1) {
            throw new IdentityAdmissionException(ORGANIZATION_NOT_UNIQUE,
                    "The verified token names more than one organization");
        }
        if (!(names.iterator().next() instanceof String alias) || alias.isBlank()) {
            throw new IdentityAdmissionException(ORGANIZATION_MISSING,
                    "The verified token's organization is not a name");
        }
        Optional<HubOrganization> found = organizations.find(key, alias);
        if (found == null) {
            throw new IdentityAdmissionException(POLICY_UNAVAILABLE, "The organization registry could not be read");
        }
        return found.orElseThrow(() -> new IdentityAdmissionException(ORGANIZATION_UNKNOWN,
                "The verified token's organization is not in the product's registry"));
    }

    /**
     * The entities the person may enter, with their roles: only the token's customer's, and none for the staff.
     *
     * @throws IdentityAdmissionException as {@link #organization} and {@link EntityMembershipResolver#authorizedEntities}
     */
    public Map<EntityId, Set<String>> authorizedEntities(URI verifiedIssuer, Object authenticatedGroups,
                                                         Object organizationClaim) {
        HubOrganization org = organization(verifiedIssuer, organizationClaim);
        if (org.kind() == HubOrganization.Kind.STAFF) {
            return Map.of();
        }
        Set<EntityId> own = customerEntities.entitiesOf(org.tenantId());
        if (own == null) {
            throw new IdentityAdmissionException(POLICY_UNAVAILABLE, "The customer's entities could not be read");
        }
        Map<EntityId, Set<String>> out = new LinkedHashMap<>();
        entities.authorizedEntities(verifiedIssuer, authenticatedGroups).forEach((entity, granted) -> {
            if (own.contains(entity)) out.put(entity, granted);
        });
        return Map.copyOf(out);
    }

    /**
     * The person's platform roles: only for the staff organization, from the staff customer's own platform grants.
     *
     * @throws IdentityAdmissionException as {@link #organization} and {@link PlatformGroupAuthorization#platformRoles}
     */
    public Set<String> platformRoles(URI verifiedIssuer, Object signedGroups, Object organizationClaim) {
        HubOrganization org = organization(verifiedIssuer, organizationClaim);
        if (org.kind() != HubOrganization.Kind.STAFF) {
            return Set.of();
        }
        if (!(signedGroups instanceof Collection<?>)) {
            throw new IdentityAdmissionException(GROUPS_NOT_A_COLLECTION, "The verified groups claim is not a list");
        }
        Map<String, Set<String>> granted = platformGrants.activePlatformGrants(key(verifiedIssuer), org.tenantId());
        if (granted == null) {
            throw new IdentityAdmissionException(POLICY_UNAVAILABLE, "The staff's platform grants could not be read");
        }
        return PlatformGroupAuthorization.rolesFor(roles, granted, signedGroups);
    }

    private ConnectionKey key(URI verifiedIssuer) {
        if (verifiedIssuer == null || audience == null || audience.isBlank()) {
            throw new IdentityAdmissionException(CONTEXT_UNAVAILABLE, "No verified issuer, or no audience configured");
        }
        return new ConnectionKey(providerId, verifiedIssuer, audience);
    }
}
