package com.documentplatform.identity.inmemory;

import com.documentplatform.identity.EntityUuid;
import com.documentplatform.identity.IdentityConnectionStatus;
import com.documentplatform.identity.IdentityProviderType;
import com.documentplatform.identity.admission.AdmissionSettings;
import com.documentplatform.identity.admission.ConnectionKey;
import com.documentplatform.identity.admission.CustomerFirstAdmission;
import com.documentplatform.identity.admission.EntityId;
import com.documentplatform.identity.admission.EntityRoleCatalog;
import com.documentplatform.identity.admission.HubOrganization;
import com.documentplatform.identity.mapping.Grant;
import com.documentplatform.identity.store.ChangeSource;
import com.documentplatform.identity.store.GrantAuthor;
import com.documentplatform.identity.store.LoginConnection;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** The in-memory hub registry, customer entities and per-customer platform grants follow the Postgres rules. */
class InMemoryHubOrganizationsTest {

    static final URI HUB = URI.create("https://hub.example.test/realms/hub");
    static final ConnectionKey KEY = new ConnectionKey("hub", HUB, "api://a");
    static final String C1 = "TEN-TEST-C1";
    static final String C2 = "TEN-TEST-C2";
    static final String OPS = "TEN-TEST-OPS";
    static final String PLATFORM = "PLATFORM_OPERATOR";

    private final InMemoryIdentityStore store = new InMemoryIdentityStore(
            Clock.fixed(Instant.parse("2026-12-20T10:00:00Z"), ZoneOffset.UTC));

    private void customer(String tenant, String... slots) {
        store.saveCustomer(tenant, "Customer " + tenant);
        store.syncSlots(tenant, List.of(slots));
        for (String s : slots) store.activate(s, "Name " + s, "admin-1", Instant.parse("2026-12-20T10:00:00Z"));
        store.insert(new LoginConnection(UUID.randomUUID(), tenant, "PRODUCT_A", "hub", IdentityProviderType.OIDC, HUB,
                null, "api://a", null, IdentityConnectionStatus.ACTIVE, 1), ChangeSource.SETUP, "setup");
    }

    private void install() {
        customer(C1, "ENT-TEST-C1");
        customer(C2, "ENT-TEST-C2A", "ENT-TEST-C2B");
        customer(OPS);
        store.addHubOrganization("PRODUCT_A", HUB, "c1", C1, HubOrganization.Kind.CUSTOMER);
        store.addHubOrganization("PRODUCT_A", HUB, "c2", C2, HubOrganization.Kind.CUSTOMER);
        store.addHubOrganization("PRODUCT_A", HUB, "ops", OPS, HubOrganization.Kind.STAFF);
        store.add("ENT-TEST-C1", "PRODUCT_A", HUB, Set.of(new Grant("Supervisors", "DOCUMENT_SUPERVISOR")));
        store.add("ENT-TEST-C2A", "PRODUCT_A", HUB, Set.of(new Grant("Supervisors", "DOCUMENT_SUPERVISOR")));
        store.changePlatform(OPS, "PRODUCT_A", HUB, Set.of(new Grant("Platform-Operators", PLATFORM)), Set.of(),
                GrantAuthor.setup("setup", "run-1"));
    }

    private static EntityId entity(String slot) {
        return EntityId.of(EntityUuid.fromSlotId(slot));
    }

    @Test
    void theRegistryIsPerProductAndIssuerAndMatchesExactly() {
        install();
        var lookup = store.hubOrganizations("PRODUCT_A");
        assertEquals(Optional.of(new HubOrganization("c2", C2, HubOrganization.Kind.CUSTOMER)), lookup.find(KEY, "c2"));
        assertEquals(Optional.empty(), lookup.find(KEY, "C2"));
        assertEquals(Optional.empty(), lookup.find(new ConnectionKey("hub", URI.create("https://other.example.test"),
                "api://a"), "c2"));
        assertEquals(Optional.empty(), store.hubOrganizations("PRODUCT_B").find(KEY, "c2"));
    }

    @Test
    void theRegistryRefusesASecondAliasAndASecondStaffOrganization() {
        install();
        assertThrows(IllegalArgumentException.class,
                () -> store.addHubOrganization("PRODUCT_A", HUB, "c1", C2, HubOrganization.Kind.CUSTOMER));
        assertThrows(IllegalArgumentException.class,
                () -> store.addHubOrganization("PRODUCT_A", HUB, "ops2", C1, HubOrganization.Kind.STAFF));
        assertThrows(IllegalArgumentException.class,
                () -> store.addHubOrganization("PRODUCT_A", HUB, "c9", "TEN-TEST-NONE", HubOrganization.Kind.CUSTOMER),
                "the customer must exist");
    }

    @Test
    void customerEntitiesAndPerCustomerPlatformGrants() {
        install();
        var lookup = store.lookup("PRODUCT_A");
        assertEquals(Set.of(entity("ENT-TEST-C2A"), entity("ENT-TEST-C2B")), store.customerEntities().entitiesOf(C2));
        assertEquals(Set.of(), store.customerEntities().entitiesOf("TEN-TEST-NONE"));
        assertEquals(java.util.Map.of("Platform-Operators", Set.of(PLATFORM)), lookup.activePlatformGrants(KEY, OPS));
        assertEquals(java.util.Map.of(), lookup.activePlatformGrants(KEY, C1));
    }

    @Test
    void customerFirstAdmissionOverTheStoreClosesBothFindings() {
        install();
        var lookup = store.lookup("PRODUCT_A");
        var admission = new CustomerFirstAdmission(lookup, lookup, lookup, store.hubOrganizations("PRODUCT_A"),
                store.customerEntities(), new Roles(),
                new AdmissionSettings(true, true, "hub", "api://a"));
        assertEquals(Set.of(entity("ENT-TEST-C1")),
                admission.authorizedEntities(HUB, List.of("Supervisors"), List.of("c1")).keySet());
        assertEquals(Set.of(entity("ENT-TEST-C2A")),
                admission.authorizedEntities(HUB, List.of("Supervisors"), List.of("c2")).keySet());
        assertEquals(Set.of(), admission.platformRoles(HUB, List.of("Platform-Operators"), List.of("c1")));
        assertEquals(Set.of(PLATFORM), admission.platformRoles(HUB, List.of("Platform-Operators"), List.of("ops")));
    }

    private static final class Roles implements EntityRoleCatalog {
        @Override
        public Optional<String> canonicalEntityRole(String configuredName) {
            if (configuredName == null) return Optional.empty();
            String n = configuredName.strip().toUpperCase(Locale.ROOT);
            return Set.of("DOCUMENT_SUPERVISOR", PLATFORM).contains(n) ? Optional.of(n) : Optional.empty();
        }

        @Override
        public boolean isPlatformRole(String canonicalRole) {
            return PLATFORM.equals(canonicalRole);
        }
    }
}
