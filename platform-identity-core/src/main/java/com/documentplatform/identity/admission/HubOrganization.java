package com.documentplatform.identity.admission;

import com.documentplatform.identity.EntityUuid;

import java.util.Objects;

/**
 * One row of the product's registry of login-hub organizations: the organization's alias exactly as the hub names it
 * in the token, the customer it belongs to, and whether it is a customer's organization or the platform staff's
 * (design note sign-in, item 4). The registry is the product's own: the hub's word alone never decides the customer.
 *
 * @param alias    the organization's alias, matched exactly (not case folded or trimmed)
 * @param tenantId the customer ({@code TEN-…}); for the staff organization, the customer whose platform grants hold
 *                 the staff's platform roles
 * @param kind     {@link Kind#CUSTOMER} or {@link Kind#STAFF}
 */
public record HubOrganization(String alias, String tenantId, Kind kind) {

    /** Whose organization it is. */
    public enum Kind {
        /** A customer's people: that customer's entities only, never a platform role. */
        CUSTOMER,
        /** The platform staff: platform roles only, never a customer's entity. */
        STAFF
    }

    public HubOrganization {
        Objects.requireNonNull(alias, "alias");
        if (alias.isBlank() || alias.length() > 200) {
            throw new IllegalArgumentException("An organization alias has 1 to 200 characters and is not blank");
        }
        EntityUuid.requireTenantId(Objects.requireNonNull(tenantId, "customer"));
        Objects.requireNonNull(kind, "kind");
    }
}
