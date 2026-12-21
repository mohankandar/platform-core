package com.documentplatform.identity.admission;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Behind a login hub every customer shares one connection key, so the token's organization decides the customer
 * before any group counts (design note sign-in, item 4; the hub proof of concept's two findings). Made-up customers.
 */
class CustomerFirstAdmissionTest {

    private static final URI HUB = URI.create("https://hub.example.test/realms/hub");
    private static final AdmissionSettings SETTINGS = new AdmissionSettings(true, true, "hub", "product-a-api");
    private static final ConnectionKey KEY = new ConnectionKey("hub", HUB, "product-a-api");

    private static final String C1 = "TEN-TEST-C1";
    private static final String C2 = "TEN-TEST-C2";
    private static final String OPS = "TEN-TEST-OPS";
    private static final EntityId C1_ONLY = EntityId.of(UUID.fromString("00000000-0000-0000-0000-0000000000c1"));
    private static final EntityId C2_A = EntityId.of(UUID.fromString("00000000-0000-0000-0000-0000000000a2"));
    private static final EntityId C2_B = EntityId.of(UUID.fromString("00000000-0000-0000-0000-0000000000b2"));

    private static final Map<String, HubOrganization> REGISTRY = Map.of(
            "c1", new HubOrganization("c1", C1, HubOrganization.Kind.CUSTOMER),
            "c2", new HubOrganization("c2", C2, HubOrganization.Kind.CUSTOMER),
            "ops", new HubOrganization("ops", OPS, HubOrganization.Kind.STAFF));

    private static final HubOrganizations ORGANIZATIONS = (key, alias) ->
            KEY.equals(key) ? Optional.ofNullable(REGISTRY.get(alias)) : Optional.empty();

    private static final CustomerEntities CUSTOMER_ENTITIES = tenant -> switch (tenant) {
        case C1 -> Set.of(C1_ONLY);
        case C2 -> Set.of(C2_A, C2_B);
        default -> Set.of();
    };

    /** Both customers named a group "Supervisors"; behind one key today's admission sees both grants. */
    private static final EntityGroupGrants GRANTS = key -> KEY.equals(key) ? Map.of(
            C1_ONLY, Map.of("Supervisors", Set.of("DOCUMENT_SUPERVISOR")),
            C2_A, Map.of("Supervisors", Set.of("DOCUMENT_SUPERVISOR"), "Team-A", Set.of("DOCUMENT_PROCESSOR")),
            C2_B, Map.of("Team-B", Set.of("DOCUMENT_PROCESSOR"))) : Map.of();

    private static final ActiveEntityCandidates CANDIDATES =
            key -> KEY.equals(key) ? Set.of(C1_ONLY, C2_A, C2_B) : Set.of();

    /** Only the staff customer holds a platform grant, on a group a customer can also name. */
    private static final PlatformGroupGrants PLATFORM = new PlatformGroupGrants() {
        @Override
        public Map<String, Set<String>> activePlatformGrants(ConnectionKey key) {
            return Map.of("Platform-Operators", Set.of(TestRoleCatalog.PLATFORM));
        }

        @Override
        public Map<String, Set<String>> activePlatformGrants(ConnectionKey key, String tenantId) {
            return KEY.equals(key) && OPS.equals(tenantId)
                    ? Map.of("Platform-Operators", Set.of(TestRoleCatalog.PLATFORM)) : Map.of();
        }
    };

    private static CustomerFirstAdmission admission() {
        return admission(ORGANIZATIONS, CUSTOMER_ENTITIES, PLATFORM);
    }

    private static CustomerFirstAdmission admission(HubOrganizations orgs, CustomerEntities entities,
                                                    PlatformGroupGrants platform) {
        return new CustomerFirstAdmission(GRANTS, CANDIDATES, platform, orgs, entities, new TestRoleCatalog(),
                SETTINGS);
    }

    @Test
    void finding1ASameNamedGroupInTwoCustomersAdmitsOnlyWithinTheTokensCustomer() {
        var today = new EntityMembershipResolver(GRANTS, CANDIDATES, new TestRoleCatalog(), SETTINGS);
        assertEquals(Set.of(C1_ONLY, C2_A), today.authorizedEntities(HUB, List.of("Supervisors")).keySet(),
                "the finding: one shared key lets a c1 supervisor into c2");

        assertEquals(Set.of(C1_ONLY), admission().authorizedEntities(HUB, List.of("Supervisors"), List.of("c1")).keySet());
        assertEquals(Set.of(C2_A), admission().authorizedEntities(HUB, List.of("Supervisors"), List.of("c2")).keySet());
        assertEquals(Set.of("DOCUMENT_SUPERVISOR"),
                admission().authorizedEntities(HUB, List.of("Supervisors"), List.of("c1")).get(C1_ONLY));
    }

    @Test
    void finding2ACustomerGroupNamedLikeTheStaffGroupGetsNoPlatformRole() {
        var today = new PlatformGroupAuthorization(new TestRoleCatalog(), PLATFORM);
        assertEquals(Set.of(TestRoleCatalog.PLATFORM), today.platformRoles(KEY, List.of("Platform-Operators")),
                "the finding: platform grants go by group name alone");

        assertEquals(Set.of(), admission().platformRoles(HUB, List.of("Platform-Operators"), List.of("c1")));
        assertEquals(Set.of(TestRoleCatalog.PLATFORM),
                admission().platformRoles(HUB, List.of("Platform-Operators"), List.of("ops")));
    }

    @Test
    void entitiesWithinOneCustomerStaySeparate() {
        assertEquals(Set.of(C2_A), admission().authorizedEntities(HUB, List.of("Team-A"), List.of("c2")).keySet());
        assertEquals(Set.of(C2_A, C2_B),
                admission().authorizedEntities(HUB, List.of("Team-A", "Team-B"), List.of("c2")).keySet());
        assertEquals(Set.of(), admission().authorizedEntities(HUB, List.of("Team-A"), List.of("c1")).keySet());
    }

    @Test
    void staffAreInNoCustomersEntityAndGetOnlyTheStaffGrants() {
        assertEquals(Map.of(), admission().authorizedEntities(HUB, List.of("Supervisors", "Team-A"), List.of("ops")));
        assertEquals(Set.of(), admission().platformRoles(HUB, List.of("Supervisors"), List.of("ops")));
        List<String> asked = new ArrayList<>();
        PlatformGroupGrants recording = new PlatformGroupGrants() {
            @Override
            public Map<String, Set<String>> activePlatformGrants(ConnectionKey key) {
                throw new AssertionError("behind the hub the merged grants are never read");
            }

            @Override
            public Map<String, Set<String>> activePlatformGrants(ConnectionKey key, String tenantId) {
                asked.add(tenantId);
                return PLATFORM.activePlatformGrants(key, tenantId);
            }
        };
        assertEquals(Set.of(TestRoleCatalog.PLATFORM), admission(ORGANIZATIONS, CUSTOMER_ENTITIES, recording)
                .platformRoles(HUB, List.of("Platform-Operators"), List.of("ops")));
        assertEquals(List.of(OPS), asked);
    }

    @Test
    void theOrganizationClaimMustBeAListOfExactlyOneKnownName() {
        CustomerFirstAdmission a = admission();
        for (Object missing : new Object[]{null, List.of(), List.of(" "), "c1", Map.of("c1", Map.of()), List.of(7)}) {
            assertEquals(ORGANIZATION_MISSING, reason(() -> a.authorizedEntities(HUB, List.of("Supervisors"), missing)),
                    String.valueOf(missing));
            assertEquals(ORGANIZATION_MISSING, reason(() -> a.platformRoles(HUB, List.of("Platform-Operators"), missing)));
        }
        assertEquals(ORGANIZATION_NOT_UNIQUE, reason(() -> a.authorizedEntities(HUB, List.of("Supervisors"),
                List.of("c1", "c2"))));
        assertEquals(ORGANIZATION_UNKNOWN, reason(() -> a.authorizedEntities(HUB, List.of("Supervisors"),
                List.of("c9"))));
        assertEquals(ORGANIZATION_UNKNOWN, reason(() -> a.platformRoles(HUB, List.of("Platform-Operators"),
                List.of("C1"))), "names are matched exactly, as the hub sends them");
        assertEquals(new HubOrganization("c2", C2, HubOrganization.Kind.CUSTOMER), a.organization(HUB, List.of("c2")));
    }

    @Test
    void aRefusalNeverRepeatsTheClaimOrAGroup() {
        IdentityAdmissionException e = assertThrows(IdentityAdmissionException.class,
                () -> admission().authorizedEntities(HUB, List.of("Supervisors"), List.of("secret-org-name")));
        assertFalse(e.getMessage().contains("secret-org-name"), e.getMessage());
        assertFalse(e.getMessage().contains("Supervisors"), e.getMessage());
    }

    @Test
    void aStoreThatCannotBeReadRefusesAsUnavailable() {
        assertEquals(POLICY_UNAVAILABLE, reason(() -> admission((k, alias) -> null, CUSTOMER_ENTITIES, PLATFORM)
                .authorizedEntities(HUB, List.of("Supervisors"), List.of("c1"))));
        assertEquals(POLICY_UNAVAILABLE, reason(() -> admission(ORGANIZATIONS, tenant -> null, PLATFORM)
                .authorizedEntities(HUB, List.of("Supervisors"), List.of("c1"))));
        PlatformGroupGrants unreadable = new PlatformGroupGrants() {
            @Override
            public Map<String, Set<String>> activePlatformGrants(ConnectionKey key) {
                return Map.of();
            }

            @Override
            public Map<String, Set<String>> activePlatformGrants(ConnectionKey key, String tenantId) {
                return null;
            }
        };
        assertEquals(POLICY_UNAVAILABLE, reason(() -> admission(ORGANIZATIONS, CUSTOMER_ENTITIES, unreadable)
                .platformRoles(HUB, List.of("Platform-Operators"), List.of("ops"))));
        PlatformGroupGrants old = key -> Map.of("Platform-Operators", Set.of(TestRoleCatalog.PLATFORM));
        assertEquals(POLICY_UNAVAILABLE, reason(() -> admission(ORGANIZATIONS, CUSTOMER_ENTITIES, old)
                .platformRoles(HUB, List.of("Platform-Operators"), List.of("ops"))),
                "a store without per-customer platform grants refuses rather than merging customers");
    }

    @Test
    void theStaffGrantsKeepTheRoleChecks() {
        PlatformGroupGrants entityRole = new PlatformGroupGrants() {
            @Override
            public Map<String, Set<String>> activePlatformGrants(ConnectionKey key) {
                return Map.of();
            }

            @Override
            public Map<String, Set<String>> activePlatformGrants(ConnectionKey key, String tenantId) {
                return Map.of("Platform-Operators", Set.of("DOCUMENT_PROCESSOR"));
            }
        };
        assertEquals(ENTITY_ROLE_IN_PLATFORM_GRANT, reason(() -> admission(ORGANIZATIONS, CUSTOMER_ENTITIES, entityRole)
                .platformRoles(HUB, List.of("Platform-Operators"), List.of("ops"))));
        assertEquals(GROUPS_NOT_A_COLLECTION, reason(() -> admission()
                .platformRoles(HUB, "Platform-Operators", List.of("ops"))));
    }

    @Test
    void aWrongRegistryRowIsAProgrammingError() {
        assertThrows(NullPointerException.class, () -> new HubOrganization("c1", null, HubOrganization.Kind.CUSTOMER));
        assertThrows(IllegalArgumentException.class, () -> new HubOrganization(" ", C1, HubOrganization.Kind.CUSTOMER));
        assertEquals("organization", CustomerFirstAdmission.DEFAULT_ORGANIZATION_CLAIM);
    }

    private static IdentityAdmissionException.Reason reason(Runnable r) {
        return assertThrows(IdentityAdmissionException.class, r::run).reason();
    }
}
