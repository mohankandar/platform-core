package com.documentplatform.identity.admission;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.CONNECTION_NOT_UNIQUE;
import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.POLICY_UNAVAILABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A signed-in person belongs to the one customer whose ACTIVE connection their token came through: they reach only
 * that customer's entities and get only that customer's platform grants. Two made-up customers whose connections
 * share one issuer stand for the case where that is not true, which today's grant lookups do not see.
 */
class ConnectionCustomerAdmissionTest {
    private static final EntityId ONE_A = EntityId.of(UUID.fromString("00000000-0000-0000-0000-0000000000a1"));
    private static final EntityId TWO_B = EntityId.of(UUID.fromString("00000000-0000-0000-0000-0000000000b2"));
    private static final URI ISSUER = URI.create("https://login.example.test/realms/shared");
    private static final ConnectionKey KEY = new ConnectionKey("customer-oidc", ISSUER, "product-a-api");
    private static final AdmissionSettings SETTINGS = new AdmissionSettings(true, true, "customer-oidc", "product-a-api");
    private static final Map<String, Set<EntityId>> ENTITIES = Map.of("TEN-ONE", Set.of(ONE_A), "TEN-TWO", Set.of(TWO_B));

    /** Both customers grant a group with the same name, as the store returns them for the shared key. */
    private static final Map<EntityId, Map<String, Set<String>>> SAME_NAMED = Map.of(
            ONE_A, Map.of("underwriters", Set.of("DOCUMENT_PROCESSOR")),
            TWO_B, Map.of("underwriters", Set.of("DOCUMENT_SUPERVISOR")));

    private static EntityMembershipResolver resolver(Map<EntityId, Map<String, Set<String>>> grants) {
        return new EntityMembershipResolver(key -> KEY.equals(key) ? grants : Map.of(),
                key -> KEY.equals(key) ? grants.keySet() : Set.of(), new TestRoleCatalog(), SETTINGS);
    }

    private static PlatformGroupAuthorization platform(Map<String, Set<String>> grants) {
        return new PlatformGroupAuthorization(new TestRoleCatalog(), key -> KEY.equals(key) ? grants : Map.of());
    }

    private static ConnectionCustomerAdmission admission(Map<EntityId, Map<String, Set<String>>> grants,
                                                         Map<String, Set<String>> platformGrants,
                                                         Set<String> customers) {
        return new ConnectionCustomerAdmission(resolver(grants), platform(platformGrants),
                key -> KEY.equals(key) ? customers : Set.of(), ENTITIES::get, SETTINGS);
    }

    private static IdentityAdmissionException.Reason refused(Runnable call) {
        return assertThrows(IdentityAdmissionException.class, call::run).reason();
    }

    /** Finding 1: a same-named group in two customers on one issuer crossed customers on today's resolver. */
    @Test
    void aSameNamedGroupInTwoCustomersOnOneIssuerAdmitsNeither() {
        assertEquals(Set.of(ONE_A, TWO_B), resolver(SAME_NAMED).authorizedEntities(ISSUER, Set.of("underwriters"))
                .keySet(), "today's resolver: the finding this class closes");
        ConnectionCustomerAdmission admission = admission(SAME_NAMED, Map.of(), Set.of("TEN-ONE", "TEN-TWO"));
        assertEquals(CONNECTION_NOT_UNIQUE, refused(() -> admission.authorizedEntities(ISSUER, Set.of("underwriters"))));
        assertEquals(CONNECTION_NOT_UNIQUE, refused(() -> admission.customerOf(ISSUER)));
    }

    /** Finding 8: a customer's group named like the staff customer's group carried the platform role. */
    @Test
    void aCustomerGroupNamedLikeTheStaffGroupGetsNoPlatformRole() {
        Map<String, Set<String>> staffGrants = Map.of("platform-staff", Set.of(TestRoleCatalog.PLATFORM));
        assertEquals(Set.of(TestRoleCatalog.PLATFORM), platform(staffGrants).platformRoles(KEY, Set.of("platform-staff")),
                "today's check: the finding this class closes");
        ConnectionCustomerAdmission admission = admission(Map.of(), staffGrants, Set.of("TEN-STAFF", "TEN-TWO"));
        assertEquals(CONNECTION_NOT_UNIQUE, refused(() -> admission.platformRoles(ISSUER, Set.of("platform-staff"))));
    }

    @Test
    void oneCustomerPerConnectionAdmitsAsToday() {
        Map<EntityId, Map<String, Set<String>>> grants = Map.of(ONE_A, Map.of("underwriters", Set.of("DOCUMENT_PROCESSOR")));
        ConnectionCustomerAdmission admission = admission(grants,
                Map.of("ops", Set.of(TestRoleCatalog.PLATFORM)), Set.of("TEN-ONE"));
        assertEquals("TEN-ONE", admission.customerOf(ISSUER));
        assertEquals(resolver(grants).authorizedEntities(ISSUER, Set.of("underwriters")),
                admission.authorizedEntities(ISSUER, Set.of("underwriters")));
        assertEquals(Set.of(TestRoleCatalog.PLATFORM), admission.platformRoles(ISSUER, Set.of("ops")));
        assertEquals(Set.of(), admission.platformRoles(ISSUER, Set.of("underwriters")));
    }

    /** A store that returns another customer's entity for this key: only the connection's customer's own count. */
    @Test
    void onlyTheConnectionsCustomersOwnEntitiesAreAdmitted() {
        ConnectionCustomerAdmission admission = admission(SAME_NAMED, Map.of(), Set.of("TEN-ONE"));
        Map<EntityId, Set<String>> admitted = admission.authorizedEntities(ISSUER, Set.of("underwriters"));
        assertEquals(Map.of(ONE_A, Set.of("DOCUMENT_PROCESSOR")), admitted);
    }

    @Test
    void noActiveConnectionAdmitsNothing() {
        ConnectionCustomerAdmission admission = admission(SAME_NAMED, Map.of("ops", Set.of(TestRoleCatalog.PLATFORM)),
                Set.of());
        assertEquals(Map.of(), admission.authorizedEntities(ISSUER, Set.of("underwriters")));
        assertEquals(Set.of(), admission.platformRoles(ISSUER, Set.of("ops")));
    }

    @Test
    void aStoreThatCannotBeReadRefuses() {
        Map<EntityId, Map<String, Set<String>>> grants = Map.of(ONE_A, Map.of("underwriters", Set.of("DOCUMENT_PROCESSOR")));
        ConnectionCustomerAdmission noCustomers = new ConnectionCustomerAdmission(resolver(grants), platform(Map.of()),
                key -> null, ENTITIES::get, SETTINGS);
        assertEquals(POLICY_UNAVAILABLE, refused(() -> noCustomers.authorizedEntities(ISSUER, Set.of("underwriters"))));
        assertEquals(POLICY_UNAVAILABLE, refused(() -> noCustomers.platformRoles(ISSUER, Set.of("underwriters"))));
        ConnectionCustomerAdmission noEntities = new ConnectionCustomerAdmission(resolver(grants), platform(Map.of()),
                key -> Set.of("TEN-ONE"), tenant -> null, SETTINGS);
        assertEquals(POLICY_UNAVAILABLE, refused(() -> noEntities.authorizedEntities(ISSUER, Set.of("underwriters"))));
    }

    @Test
    void theCallerIsToldNothingAboutOtherCustomers() {
        ConnectionCustomerAdmission admission = admission(SAME_NAMED, Map.of(), Set.of("TEN-ONE", "TEN-TWO"));
        IdentityAdmissionException e = assertThrows(IdentityAdmissionException.class,
                () -> admission.authorizedEntities(ISSUER, Set.of("underwriters")));
        for (String hidden : new String[]{"TEN-ONE", "TEN-TWO", "underwriters", ISSUER.toString()}) {
            assertEquals(-1, e.getMessage().indexOf(hidden), e.getMessage());
        }
    }
}
