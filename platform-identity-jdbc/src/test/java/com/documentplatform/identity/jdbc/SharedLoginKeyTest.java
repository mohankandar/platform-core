package com.documentplatform.identity.jdbc;

import com.documentplatform.identity.EntityUuid;
import com.documentplatform.identity.admission.ActiveEntityCandidates;
import com.documentplatform.identity.admission.AdmissionSettings;
import com.documentplatform.identity.admission.ConnectionKey;
import com.documentplatform.identity.admission.EntityGroupGrants;
import com.documentplatform.identity.admission.EntityId;
import com.documentplatform.identity.admission.EntityMembershipResolver;
import com.documentplatform.identity.admission.EntityRoleCatalog;
import com.documentplatform.identity.admission.IdentityAdmissionException;
import com.documentplatform.identity.admission.PlatformGroupAuthorization;
import com.documentplatform.identity.admission.PlatformGroupGrants;
import com.documentplatform.identity.inmemory.InMemoryIdentityStore;
import com.documentplatform.identity.mapping.Grant;
import com.documentplatform.identity.signin.DevelopmentLicence;
import com.documentplatform.identity.signin.OidcTestSignIn;
import com.documentplatform.identity.store.ChangeSource;
import com.documentplatform.identity.store.ConnectionOutcome;
import com.documentplatform.identity.IdentityConnectionStatus;
import com.documentplatform.identity.IdentityProviderType;
import com.documentplatform.identity.store.LoginConnection;
import com.documentplatform.identity.store.LoginConnections;
import com.documentplatform.identity.testkit.MockIssuer;
import com.documentplatform.identity.store.EntityStore;
import com.documentplatform.identity.store.GrantAuthor;
import com.documentplatform.identity.store.GroupGrantStore;
import com.documentplatform.identity.store.LoginConnectionStore;
import com.documentplatform.identity.store.PlatformGrantStore;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.sql.DataSource;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.NO_ADMISSION_POLICY;
import static com.documentplatform.identity.store.ConnectionOutcome.Result.ACTIVATED;
import static com.documentplatform.identity.store.ConnectionOutcome.Result.IDN_CONNECTION_KEY_IN_USE;
import static com.documentplatform.identity.store.ConnectionOutcome.Result.ROLLED_BACK;
import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.POLICY_UNAVAILABLE;
import static com.documentplatform.identity.jdbc.PostgresIdentityStoresTest.DML;
import static com.documentplatform.identity.jdbc.PostgresIdentityStoresTest.ISSUER;
import static com.documentplatform.identity.jdbc.PostgresIdentityStoresTest.T;
import static com.documentplatform.identity.jdbc.PostgresIdentityStoresTest.connection;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A login connection key (provider ID, issuer, audience) that more than one customer's ACTIVE connection matches
 * cannot say whose person signed in, so the sign-in lookups refuse instead of joining the customers' grants: a
 * same-named group never crosses customers, and one customer's platform grants never reach another's people. Made-up
 * customers, in memory and in Postgres as the DML-only app user.
 */
class SharedLoginKeyTest {

    static final String AUD = "api://product-a";
    static final ConnectionKey KEY = new ConnectionKey("okta", ISSUER, AUD);
    static final AdmissionSettings SETTINGS = new AdmissionSettings(true, true, "okta", AUD);
    static final String ONE = "TEN-ONE-0001";
    static final String TWO = "TEN-TWO-0001";
    static final String ONE_SLOT = "ENT-ONE-0001";
    static final String TWO_SLOT = "ENT-TWO-0001";

    static final EntityRoleCatalog ROLES = new EntityRoleCatalog() {
        @Override
        public Optional<String> canonicalEntityRole(String name) {
            return List.of("READER", "PLATFORM_OPS").stream().filter(r -> r.equals(name)).findFirst();
        }

        @Override
        public boolean isPlatformRole(String role) {
            return role.equals("PLATFORM_OPS");
        }
    };

    record World(EntityStore entities, LoginConnectionStore connections, GroupGrantStore grants,
                 PlatformGrantStore platform, Object lookup) {

        EntityMembershipResolver resolver() {
            return new EntityMembershipResolver((EntityGroupGrants) lookup, (ActiveEntityCandidates) lookup, ROLES,
                    SETTINGS);
        }

        PlatformGroupAuthorization platformAuthorization() {
            return new PlatformGroupAuthorization(ROLES, (PlatformGroupGrants) lookup);
        }

        LoginConnections service() {
            return new LoginConnections(connections, new OidcTestSignIn(MockIssuer.fetch(), Clock.systemUTC()),
                    DevelopmentLicence.NONE);
        }

        /** A VALIDATED connection of the customer for PRODUCT_A, with a passed test sign-in. */
        LoginConnection validated(String tenant, String audience) {
            LoginConnection draft = new LoginConnection(UUID.randomUUID(), tenant, "PRODUCT_A", "okta",
                    IdentityProviderType.OIDC, ISSUER, "product_a-web", audience, null, IdentityConnectionStatus.DRAFT, 1);
            LoginConnection v1 = connections.insert(draft, ChangeSource.APP, "admin-1");
            LoginConnection ok = new LoginConnection(v1.connectionId(), tenant, "PRODUCT_A", "okta",
                    IdentityProviderType.OIDC, ISSUER, "product_a-web", audience, null,
                    IdentityConnectionStatus.VALIDATED, 1);
            return connections.updateTested(ok, 1, ChangeSource.APP, "admin-1").orElseThrow();
        }

        void customerOnly(String tenant, String slot, String name) {
            entities.saveCustomer(tenant, name + " Customer");
            entities.syncSlots(tenant, List.of(slot));
            entities.activate(slot, name, "admin-1", T);
        }

        void customer(String tenant, String slot, String name) {
            entities.saveCustomer(tenant, name + " Customer");
            entities.syncSlots(tenant, List.of(slot));
            entities.activate(slot, name, "admin-1", T);
            connections.insert(connection(tenant, "PRODUCT_A", AUD), ChangeSource.SETUP, "setup");
        }
    }

    static World world(String kind) {
        if (kind.equals("memory")) {
            InMemoryIdentityStore s = new InMemoryIdentityStore();
            return new World(s, s, s, s, s.lookup("PRODUCT_A"));
        }
        DataSource app = Pg.migrated().appUser(DML);
        IdentitySchema.verify(app);
        PostgresGroupGrantStore grants = new PostgresGroupGrantStore(app);
        return new World(new PostgresEntityStore(app), new PostgresLoginConnectionStore(app), grants, grants,
                new PostgresIdentityLookup(app, "PRODUCT_A"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void aSameNamedGroupInTwoCustomersOnOneKeyAdmitsNeither(String kind) {
        World w = world(kind);
        w.customer(ONE, ONE_SLOT, "One");
        w.customer(TWO, TWO_SLOT, "Two");
        w.grants().add(ONE_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant("underwriters", "READER")));
        w.grants().add(TWO_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant("underwriters", "READER")));

        assertNull(((ActiveEntityCandidates) w.lookup()).find(KEY));
        assertNull(((EntityGroupGrants) w.lookup()).activeGrants(KEY));
        IdentityAdmissionException e = assertThrows(IdentityAdmissionException.class,
                () -> w.resolver().authorizedEntities(ISSUER, List.of("underwriters")));
        assertEquals(POLICY_UNAVAILABLE, e.reason());
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void oneCustomersPlatformGroupNameGivesNoOneOnTheSharedKeyThePlatformRole(String kind) {
        World w = world(kind);
        w.customer(ONE, ONE_SLOT, "One");
        w.customer(TWO, TWO_SLOT, "Two");
        w.platform().changePlatform(ONE, "PRODUCT_A", ISSUER, List.of(new Grant("platform-staff", "PLATFORM_OPS")),
                List.of(), GrantAuthor.setup("setup", "run-1"));

        assertNull(((PlatformGroupGrants) w.lookup()).activePlatformGrants(KEY));
        IdentityAdmissionException e = assertThrows(IdentityAdmissionException.class,
                () -> w.platformAuthorization().platformRoles(KEY, List.of("platform-staff")));
        assertEquals(NO_ADMISSION_POLICY, e.reason());
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void oneCustomerOnTheKeyIsAdmittedAsBefore(String kind) {
        World w = world(kind);
        w.customer(ONE, ONE_SLOT, "One");
        w.grants().add(ONE_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant("underwriters", "READER")));
        w.platform().changePlatform(ONE, "PRODUCT_A", ISSUER, List.of(new Grant("platform-staff", "PLATFORM_OPS")),
                List.of(), GrantAuthor.setup("setup", "run-1"));

        EntityId one = EntityId.of(EntityUuid.fromSlotId(ONE_SLOT));
        assertEquals(Map.of(one, Set.of("READER")), w.resolver().authorizedEntities(ISSUER, List.of("underwriters")));
        assertEquals(Set.of("PLATFORM_OPS"), w.platformAuthorization().platformRoles(KEY, List.of("platform-staff")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void activationRefusesAKeyAnotherCustomerHasActive(String kind) {
        World w = world(kind);
        w.customer(ONE, ONE_SLOT, "One");
        w.customerOnly(TWO, TWO_SLOT, "Two");
        LoginConnection same = w.validated(TWO, AUD);

        ConnectionOutcome refused = w.service().activate(TWO, "PRODUCT_A", same.connectionId(),
                same.configurationVersion(), "admin-2");
        assertEquals(IDN_CONNECTION_KEY_IN_USE, refused.result());
        assertEquals(IdentityConnectionStatus.VALIDATED, w.connections().find(same.connectionId()).orElseThrow().status());
        assertEquals(java.util.Optional.empty(), w.connections().active(TWO, "PRODUCT_A"));

        w.service().discardDraft(TWO, "PRODUCT_A", same.connectionId(), same.configurationVersion(), "admin-2");
        LoginConnection own = w.validated(TWO, "api://product-a-two");
        assertEquals(ACTIVATED, w.service().activate(TWO, "PRODUCT_A", own.connectionId(),
                own.configurationVersion(), "admin-2").result());
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void rollbackRefusesAKeyAnotherCustomerHasTakenMeanwhile(String kind) {
        World w = world(kind);
        w.customerOnly(ONE, ONE_SLOT, "One");
        w.customerOnly(TWO, TWO_SLOT, "Two");
        LoginConnection first = w.validated(ONE, AUD);
        assertEquals(ACTIVATED, w.service().activate(ONE, "PRODUCT_A", first.connectionId(),
                first.configurationVersion(), "admin-1").result());
        LoginConnection moved = w.validated(ONE, "api://product-a-one");
        assertEquals(ACTIVATED, w.service().activate(ONE, "PRODUCT_A", moved.connectionId(),
                moved.configurationVersion(), "admin-1").result());
        LoginConnection two = w.validated(TWO, AUD);
        assertEquals(ACTIVATED, w.service().activate(TWO, "PRODUCT_A", two.connectionId(),
                two.configurationVersion(), "admin-2").result());

        assertEquals(IDN_CONNECTION_KEY_IN_USE, w.service().rollback(ONE, "PRODUCT_A", "admin-1").result());
        assertEquals("api://product-a-one", w.connections().active(ONE, "PRODUCT_A").orElseThrow().apiAudience());

        LoginConnection twoMoved = w.validated(TWO, "api://product-a-two");
        assertEquals(ACTIVATED, w.service().activate(TWO, "PRODUCT_A", twoMoved.connectionId(),
                twoMoved.configurationVersion(), "admin-2").result());
        assertEquals(ROLLED_BACK, w.service().rollback(ONE, "PRODUCT_A", "admin-1").result());
    }

    @org.junit.jupiter.api.Test
    void aStoreThatCannotTellRefusesActivation() {
        InMemoryIdentityStore s = new InMemoryIdentityStore();
        s.saveCustomer(TWO, "Two Customer");
        LoginConnectionStore blind = new LoginConnectionStore() {
            public java.util.Optional<LoginConnection> active(String t, String p) { return s.active(t, p); }
            public java.util.Optional<LoginConnection> find(UUID id) { return s.find(id); }
            public LoginConnection insert(LoginConnection c, ChangeSource src, String by) { return s.insert(c, src, by); }
            public java.util.Optional<LoginConnection> update(LoginConnection c, long v, ChangeSource src, String by) {
                return s.update(c, v, src, by);
            }
            public List<com.documentplatform.identity.store.ConnectionChange> history(UUID id) { return s.history(id); }
            public java.util.Optional<LoginConnection> activate(UUID id, long v, ChangeSource src, String by) {
                return s.activate(id, v, src, by);
            }
        };
        LoginConnection v1 = blind.insert(new LoginConnection(UUID.randomUUID(), TWO, "PRODUCT_A", "okta",
                IdentityProviderType.OIDC, ISSUER, "product_a-web", AUD, null, IdentityConnectionStatus.VALIDATED, 1),
                ChangeSource.APP, "admin-2");
        LoginConnections service = new LoginConnections(blind, new OidcTestSignIn(MockIssuer.fetch(),
                Clock.systemUTC()), DevelopmentLicence.NONE);
        assertEquals(IDN_CONNECTION_KEY_IN_USE, service.activate(TWO, "PRODUCT_A", v1.connectionId(), 1, "admin-2")
                .result());
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void theBindingLookupBindsNoOneWhenTwoCustomersShareTheKey(String kind) {
        World w = world(kind);
        w.customer(ONE, ONE_SLOT, "One");
        w.customerOnly(TWO, "ENT-TWO-0002", "Two");
        w.entities().suspend("ENT-TWO-0002");
        w.connections().insert(connection(TWO, "PRODUCT_A", AUD), ChangeSource.SETUP, "setup");

        assertEquals(java.util.Optional.empty(), ((com.documentplatform.identity.OidcConnectionBindingResolver)
                w.lookup()).findActive("okta", ISSUER, AUD));
    }
}
