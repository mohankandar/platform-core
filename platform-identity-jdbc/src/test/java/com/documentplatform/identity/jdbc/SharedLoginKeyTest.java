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

import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.NO_ADMISSION_POLICY;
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
}
