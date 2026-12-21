package com.documentplatform.identity.jdbc;

import com.documentplatform.identity.admission.AdmissionSettings;
import com.documentplatform.identity.admission.ConnectionCustomerAdmission;
import com.documentplatform.identity.admission.ConnectionCustomers;
import com.documentplatform.identity.admission.ConnectionKey;
import com.documentplatform.identity.admission.CustomerEntities;
import com.documentplatform.identity.admission.EntityGroupGrants;
import com.documentplatform.identity.admission.EntityId;
import com.documentplatform.identity.admission.EntityMembershipResolver;
import com.documentplatform.identity.admission.EntityRoleCatalog;
import com.documentplatform.identity.admission.IdentityAdmissionException;
import com.documentplatform.identity.admission.ActiveEntityCandidates;
import com.documentplatform.identity.admission.PlatformGroupAuthorization;
import com.documentplatform.identity.admission.PlatformGroupGrants;
import com.documentplatform.identity.EntityUuid;
import com.documentplatform.identity.inmemory.InMemoryIdentityStore;
import com.documentplatform.identity.mapping.Grant;
import com.documentplatform.identity.store.ChangeSource;
import com.documentplatform.identity.store.EntityStore;
import com.documentplatform.identity.store.GrantAuthor;
import com.documentplatform.identity.store.GroupGrantStore;
import com.documentplatform.identity.store.LoginConnectionStore;
import com.documentplatform.identity.store.PlatformGrantStore;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.CONNECTION_NOT_UNIQUE;
import static com.documentplatform.identity.jdbc.PostgresIdentityStoresTest.ISSUER;
import static com.documentplatform.identity.jdbc.PostgresIdentityStoresTest.DML;
import static com.documentplatform.identity.jdbc.PostgresIdentityStoresTest.T;
import static com.documentplatform.identity.jdbc.PostgresIdentityStoresTest.connection;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The connection's customer, on the real stores (in memory and Postgres as the DML-only app user): two made-up
 * customers whose ACTIVE connections share one issuer, which the schema allows, and each customer on its own.
 */
class ConnectionCustomerAdmissionStoresTest {

    static final String AUD = "api://product-a";
    static final ConnectionKey KEY = new ConnectionKey("okta", ISSUER, AUD);
    static final AdmissionSettings SETTINGS = new AdmissionSettings(true, true, "okta", AUD);
    static final String ONE = "TEN-ONE-0001";
    static final String TWO = "TEN-TWO-0001";
    static final String ONE_SLOT = "ENT-ONE-0001";
    static final String TWO_SLOT = "ENT-TWO-0001";
    static final EntityId ONE_ENTITY = EntityId.of(EntityUuid.fromSlotId(ONE_SLOT));

    /** Made-up roles: READER per entity, PLATFORM_OPS platform-wide. */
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
                 PlatformGrantStore platform, Object lookup, Object customerLookup) {

        ConnectionCustomers customers() {
            return (ConnectionCustomers) customerLookup;
        }

        CustomerEntities customerEntities() {
            return (CustomerEntities) customerLookup;
        }

        EntityMembershipResolver resolver() {
            return new EntityMembershipResolver((EntityGroupGrants) lookup, (ActiveEntityCandidates) lookup, ROLES,
                    SETTINGS);
        }

        PlatformGroupAuthorization platformAuthorization() {
            return new PlatformGroupAuthorization(ROLES, (PlatformGroupGrants) lookup);
        }

        ConnectionCustomerAdmission admission() {
            return new ConnectionCustomerAdmission(resolver(), platformAuthorization(), customers(),
                    customerEntities(), SETTINGS);
        }

        /** A customer with one ACTIVE entity and an ACTIVE PRODUCT_A connection on the shared issuer. */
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
            return new World(s, s, s, s, s.lookup("PRODUCT_A"), s.connectionCustomers("PRODUCT_A"));
        }
        DataSource app = Pg.migrated().appUser(DML);
        IdentitySchema.verify(app);
        PostgresGroupGrantStore grants = new PostgresGroupGrantStore(app);
        return new World(new PostgresEntityStore(app), new PostgresLoginConnectionStore(app), grants, grants,
                new PostgresIdentityLookup(app, "PRODUCT_A"), new PostgresConnectionCustomers(app, "PRODUCT_A"));
    }

    /** Finding 1, on the stores: the same group name granted by two customers behind one issuer. */
    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void aSameNamedGroupInTwoCustomersOnOneIssuerAdmitsNeither(String kind) {
        World w = world(kind);
        w.customer(ONE, ONE_SLOT, "One");
        w.customer(TWO, TWO_SLOT, "Two");
        w.grants().add(ONE_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant("underwriters", "READER")));
        w.grants().add(TWO_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant("underwriters", "READER")));

        assertEquals(Set.of(ONE, TWO), w.customers().customersOf(KEY));
        assertEquals(2, w.resolver().authorizedEntities(ISSUER, List.of("underwriters")).size(),
                "today's resolver admits into both customers: the finding");
        IdentityAdmissionException e = assertThrows(IdentityAdmissionException.class,
                () -> w.admission().authorizedEntities(ISSUER, List.of("underwriters")));
        assertEquals(CONNECTION_NOT_UNIQUE, e.reason());
    }

    /** Finding 8, on the stores: only one customer has platform grants, and another names its group the same. */
    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void aGroupNamedLikeAnotherCustomersPlatformGroupGetsNoPlatformRole(String kind) {
        World w = world(kind);
        w.customer(ONE, ONE_SLOT, "One");
        w.customer(TWO, TWO_SLOT, "Two");
        w.platform().changePlatform(ONE, "PRODUCT_A", ISSUER, List.of(new Grant("platform-staff", "PLATFORM_OPS")),
                List.of(), GrantAuthor.setup("setup", "run-1"));

        assertEquals(Set.of("PLATFORM_OPS"), w.platformAuthorization().platformRoles(KEY, List.of("platform-staff")),
                "today's check gives the role to anyone behind the issuer with that group name: the finding");
        IdentityAdmissionException e = assertThrows(IdentityAdmissionException.class,
                () -> w.admission().platformRoles(ISSUER, List.of("platform-staff")));
        assertEquals(CONNECTION_NOT_UNIQUE, e.reason());
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void aCustomerOnItsOwnIssuerKeyIsAdmittedAsToday(String kind) {
        World w = world(kind);
        w.customer(ONE, ONE_SLOT, "One");
        w.grants().add(ONE_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant("underwriters", "READER")));
        w.platform().changePlatform(ONE, "PRODUCT_A", ISSUER, List.of(new Grant("platform-staff", "PLATFORM_OPS")),
                List.of(), GrantAuthor.setup("setup", "run-1"));

        assertEquals(ONE, w.admission().customerOf(ISSUER));
        assertEquals(Map.of(ONE_ENTITY, Set.of("READER")), w.admission().authorizedEntities(ISSUER,
                List.of("underwriters")));
        assertEquals(w.resolver().authorizedEntities(ISSUER, List.of("underwriters")),
                w.admission().authorizedEntities(ISSUER, List.of("underwriters")));
        assertEquals(Set.of("PLATFORM_OPS"), w.admission().platformRoles(ISSUER, List.of("platform-staff")));
        assertEquals(Set.of(ONE_ENTITY), w.customerEntities().entitiesOf(ONE));
        assertEquals(Set.of(), w.customerEntities().entitiesOf(TWO), "a customer not stored has none");
        assertEquals(Set.of(), w.customers().customersOf(new ConnectionKey("okta", ISSUER, "api://product-b")));
        assertEquals(Set.of(), w.customers().customersOf(new ConnectionKey("", ISSUER, AUD)), "blank provider");
    }
}
