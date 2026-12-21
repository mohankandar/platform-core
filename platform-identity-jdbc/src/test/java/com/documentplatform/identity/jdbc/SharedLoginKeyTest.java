package com.documentplatform.identity.jdbc;

import com.documentplatform.identity.EntityUuid;
import com.documentplatform.identity.IdentityConnectionStatus;
import com.documentplatform.identity.IdentityProviderType;
import com.documentplatform.identity.OidcConnectionBindingResolver;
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
import com.documentplatform.identity.store.ConnectionChange;
import com.documentplatform.identity.store.ConnectionOutcome;
import com.documentplatform.identity.store.EntityStore;
import com.documentplatform.identity.store.GrantAuthor;
import com.documentplatform.identity.store.GroupGrantStore;
import com.documentplatform.identity.store.LoginConnection;
import com.documentplatform.identity.store.LoginConnectionStore;
import com.documentplatform.identity.store.LoginConnections;
import com.documentplatform.identity.store.PlatformGrantStore;
import com.documentplatform.identity.testkit.MockIssuer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.sql.DataSource;
import java.time.Clock;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.NO_ADMISSION_POLICY;
import static com.documentplatform.identity.admission.IdentityAdmissionException.Reason.POLICY_UNAVAILABLE;
import static com.documentplatform.identity.jdbc.PostgresIdentityStoresTest.DML;
import static com.documentplatform.identity.jdbc.PostgresIdentityStoresTest.ISSUER;
import static com.documentplatform.identity.jdbc.PostgresIdentityStoresTest.T;
import static com.documentplatform.identity.store.ConnectionOutcome.Result.ACTIVATED;
import static com.documentplatform.identity.store.ConnectionOutcome.Result.IDN_CONNECTION_KEY_IN_USE;
import static com.documentplatform.identity.store.ConnectionOutcome.Result.ROLLED_BACK;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * One login connection key (provider ID, issuer, API audience) per product belongs to at most one customer. The
 * stores refuse every write that would leave a second customer's connection ACTIVE on a key, and
 * {@link LoginConnections} names it ({@code IDN_CONNECTION_KEY_IN_USE}). Data that already holds two customers on one
 * key (written before this rule) cannot say whose person signed in, so the sign-in lookups refuse instead of joining
 * the customers' grants. Made-up customers, in memory and in Postgres as the DML-only app user.
 */
class SharedLoginKeyTest {

    static final String AUD = "api://product-a";
    static final String AUD_ONE = "api://product-a-one";
    static final String AUD_TWO = "api://product-a-two";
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

    record World(Pg db, EntityStore entities, LoginConnectionStore connections, GroupGrantStore grants,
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

        void customer(String tenant, String slot, String name) {
            entities.saveCustomer(tenant, name + " Customer");
            entities.syncSlots(tenant, List.of(slot));
            entities.activate(slot, name, "admin-1", T);
        }

        LoginConnection active(String tenant, String audience) {
            return connections.insert(connection(tenant, audience, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP,
                    "setup");
        }

        /** A VALIDATED connection of the customer, with a passed test sign-in. */
        LoginConnection validated(String tenant, String audience) {
            LoginConnection v1 = connections.insert(connection(tenant, audience, IdentityConnectionStatus.DRAFT),
                    ChangeSource.APP, "admin-1");
            LoginConnection ok = new LoginConnection(v1.connectionId(), tenant, "PRODUCT_A", "okta",
                    IdentityProviderType.OIDC, ISSUER, "product_a-web", audience, null,
                    IdentityConnectionStatus.VALIDATED, 1);
            return connections.updateTested(ok, 1, ChangeSource.APP, "admin-1").orElseThrow();
        }

        /**
         * Data written before the one-customer-per-key rule: customer TWO's ACTIVE connection moved onto customer
         * ONE's key by the schema owner (the stores no longer write it; from schema version 7 the database refuses
         * it too).
         */
        void sharedKeyFromBefore() {
            LoginConnection two = active(TWO, AUD_TWO);
            db.exec("update idn_login_connection set api_audience = '" + AUD + "' where connection_id = '"
                    + two.connectionId() + "'");
        }
    }

    static LoginConnection connection(String tenant, String audience, IdentityConnectionStatus status) {
        return connection(tenant, ISSUER, audience, status);
    }

    static LoginConnection connection(String tenant, URI issuer, String audience, IdentityConnectionStatus status) {
        return new LoginConnection(UUID.randomUUID(), tenant, "PRODUCT_A", "okta", IdentityProviderType.OIDC, issuer,
                "product_a-web", audience, null, status, 1);
    }

    /** The person's platform roles, or none when the library refuses. */
    static Set<String> platformRolesOrNone(World w, ConnectionKey key, List<String> groups) {
        try {
            return w.platformAuthorization().platformRoles(key, groups);
        } catch (IdentityAdmissionException e) {
            return Set.of();
        }
    }

    static World world(String kind) {
        if (kind.equals("memory")) {
            InMemoryIdentityStore s = new InMemoryIdentityStore();
            return new World(null, s, s, s, s, s.lookup("PRODUCT_A"));
        }
        Pg db = Pg.migrated();
        if (kind.equals("postgres-old")) {
            // Data from before the database's own one-customer-per-key index (schema version 7): the only way the old
            // state can exist. The stores' own checks still run.
            db.exec("drop index idn_login_connection_one_key");
        }
        DataSource app = db.appUser(DML);
        IdentitySchema.verify(app);
        PostgresGroupGrantStore grants = new PostgresGroupGrantStore(app);
        return new World(db, new PostgresEntityStore(app), new PostgresLoginConnectionStore(app), grants, grants,
                new PostgresIdentityLookup(app, "PRODUCT_A"));
    }

    static World twoCustomers(String kind) {
        World w = world(kind);
        w.customer(ONE, ONE_SLOT, "One");
        w.customer(TWO, TWO_SLOT, "Two");
        return w;
    }

    // ---- data from before the rule: the lookups refuse

    @Test
    void aSameNamedGroupInTwoCustomersOnOneKeyAdmitsNeither() {
        World w = twoCustomers("postgres-old");
        w.active(ONE, AUD);
        w.sharedKeyFromBefore();
        w.grants().add(ONE_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant("underwriters", "READER")));
        w.grants().add(TWO_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant("underwriters", "READER")));

        assertNull(((ActiveEntityCandidates) w.lookup()).find(KEY));
        assertNull(((EntityGroupGrants) w.lookup()).activeGrants(KEY));
        IdentityAdmissionException e = assertThrows(IdentityAdmissionException.class,
                () -> w.resolver().authorizedEntities(ISSUER, List.of("underwriters")));
        assertEquals(POLICY_UNAVAILABLE, e.reason());
    }

    @Test
    void oneCustomersPlatformGroupNameGivesNoOneOnTheSharedKeyThePlatformRole() {
        World w = twoCustomers("postgres-old");
        w.active(ONE, AUD);
        w.sharedKeyFromBefore();
        w.platform().changePlatform(ONE, "PRODUCT_A", ISSUER, List.of(new Grant("platform-staff", "PLATFORM_OPS")),
                List.of(), GrantAuthor.setup("setup", "run-1"));

        assertNull(((PlatformGroupGrants) w.lookup()).activePlatformGrants(KEY));
        IdentityAdmissionException e = assertThrows(IdentityAdmissionException.class,
                () -> w.platformAuthorization().platformRoles(KEY, List.of("platform-staff")));
        assertEquals(NO_ADMISSION_POLICY, e.reason());
    }

    @Test
    void theBindingLookupBindsNoOneWhenTwoCustomersShareTheKey() {
        World w = twoCustomers("postgres-old");
        w.entities().suspend(TWO_SLOT);
        w.active(ONE, AUD);
        w.sharedKeyFromBefore();

        assertEquals(Optional.empty(), ((OidcConnectionBindingResolver) w.lookup()).findActive("okta", ISSUER, AUD));
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void oneCustomerOnTheKeyIsAdmittedAsBefore(String kind) {
        World w = world(kind);
        w.customer(ONE, ONE_SLOT, "One");
        w.active(ONE, AUD);
        w.grants().add(ONE_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant("underwriters", "READER")));
        w.platform().changePlatform(ONE, "PRODUCT_A", ISSUER, List.of(new Grant("platform-staff", "PLATFORM_OPS")),
                List.of(), GrantAuthor.setup("setup", "run-1"));

        EntityId one = EntityId.of(EntityUuid.fromSlotId(ONE_SLOT));
        assertEquals(Map.of(one, Set.of("READER")), w.resolver().authorizedEntities(ISSUER, List.of("underwriters")));
        assertEquals(Set.of("PLATFORM_OPS"), w.platformAuthorization().platformRoles(KEY, List.of("platform-staff")));
        assertEquals(one.value(), ((OidcConnectionBindingResolver) w.lookup()).findActive("okta", ISSUER, AUD)
                .orElseThrow().tenantId());
    }

    // ---- the stores refuse a second customer on a key

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void insertingAnActiveConnectionOnAnotherCustomersKeyIsRefused(String kind) {
        World w = twoCustomers(kind);
        w.active(ONE, AUD);

        assertThrows(IllegalStateException.class, () -> w.active(TWO, AUD));
        assertEquals(Optional.empty(), w.connections().active(TWO, "PRODUCT_A"));
        w.active(TWO, AUD_TWO);
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void movingAnActiveConnectionOntoAnotherCustomersKeyIsRefused(String kind) {
        World w = twoCustomers(kind);
        w.active(ONE, AUD);
        LoginConnection two = w.active(TWO, AUD_TWO);

        LoginConnection moved = new LoginConnection(two.connectionId(), TWO, "PRODUCT_A", "okta",
                IdentityProviderType.OIDC, ISSUER, "product_a-web", AUD, null, IdentityConnectionStatus.ACTIVE, 1);
        assertThrows(IllegalStateException.class,
                () -> w.connections().update(moved, 1, ChangeSource.SETUP, "setup"));
        assertEquals(AUD_TWO, w.connections().active(TWO, "PRODUCT_A").orElseThrow().apiAudience());
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void theStoresActivateRefusesAnotherCustomersKey(String kind) {
        World w = twoCustomers(kind);
        w.active(ONE, AUD);
        LoginConnection same = w.validated(TWO, AUD);

        assertThrows(IllegalStateException.class, () -> w.connections().activate(same.connectionId(),
                same.configurationVersion(), ChangeSource.APP, "admin-2"));
        assertEquals(IdentityConnectionStatus.VALIDATED, w.connections().find(same.connectionId()).orElseThrow().status());
        assertEquals(Optional.empty(), w.connections().active(TWO, "PRODUCT_A"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void theStoresRollbackRefusesAKeyAnotherCustomerHasTakenMeanwhile(String kind) {
        World w = twoCustomers(kind);
        LoginConnection first = w.active(TWO, AUD);
        LoginConnection own = w.validated(TWO, AUD_TWO);
        w.connections().activate(own.connectionId(), own.configurationVersion(), ChangeSource.APP, "admin-2")
                .orElseThrow();
        w.active(ONE, AUD);

        assertThrows(IllegalStateException.class, () -> w.connections().rollback(TWO, "PRODUCT_A", ChangeSource.APP,
                "admin-2"));
        assertEquals(AUD_TWO, w.connections().active(TWO, "PRODUCT_A").orElseThrow().apiAudience());
        assertEquals(IdentityConnectionStatus.DISABLED, w.connections().find(first.connectionId()).orElseThrow().status());
    }

    // ---- LoginConnections names the refusal

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void activationRefusesAKeyAnotherCustomerHasActive(String kind) {
        World w = twoCustomers(kind);
        w.active(ONE, AUD);
        LoginConnection same = w.validated(TWO, AUD);

        ConnectionOutcome refused = w.service().activate(TWO, "PRODUCT_A", same.connectionId(),
                same.configurationVersion(), "admin-2");
        assertEquals(IDN_CONNECTION_KEY_IN_USE, refused.result());
        assertEquals(IdentityConnectionStatus.VALIDATED, w.connections().find(same.connectionId()).orElseThrow().status());
        assertEquals(Optional.empty(), w.connections().active(TWO, "PRODUCT_A"));

        w.service().discardDraft(TWO, "PRODUCT_A", same.connectionId(), same.configurationVersion(), "admin-2");
        LoginConnection own = w.validated(TWO, AUD_TWO);
        assertEquals(ACTIVATED, w.service().activate(TWO, "PRODUCT_A", own.connectionId(),
                own.configurationVersion(), "admin-2").result());
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void rollbackRefusesAKeyAnotherCustomerHasTakenMeanwhile(String kind) {
        World w = twoCustomers(kind);
        LoginConnection first = w.validated(ONE, AUD);
        assertEquals(ACTIVATED, w.service().activate(ONE, "PRODUCT_A", first.connectionId(),
                first.configurationVersion(), "admin-1").result());
        LoginConnection moved = w.validated(ONE, AUD_ONE);
        assertEquals(ACTIVATED, w.service().activate(ONE, "PRODUCT_A", moved.connectionId(),
                moved.configurationVersion(), "admin-1").result());
        LoginConnection two = w.validated(TWO, AUD);
        assertEquals(ACTIVATED, w.service().activate(TWO, "PRODUCT_A", two.connectionId(),
                two.configurationVersion(), "admin-2").result());

        assertEquals(IDN_CONNECTION_KEY_IN_USE, w.service().rollback(ONE, "PRODUCT_A", "admin-1").result());
        assertEquals(AUD_ONE, w.connections().active(ONE, "PRODUCT_A").orElseThrow().apiAudience());

        LoginConnection twoMoved = w.validated(TWO, AUD_TWO);
        assertEquals(ACTIVATED, w.service().activate(TWO, "PRODUCT_A", twoMoved.connectionId(),
                twoMoved.configurationVersion(), "admin-2").result());
        assertEquals(ROLLED_BACK, w.service().rollback(ONE, "PRODUCT_A", "admin-1").result());
    }

    @Test
    void aStoreThatCannotTellRefusesActivation() {
        InMemoryIdentityStore s = new InMemoryIdentityStore();
        s.saveCustomer(TWO, "Two Customer");
        LoginConnectionStore blind = new LoginConnectionStore() {
            public Optional<LoginConnection> active(String t, String p) { return s.active(t, p); }
            public Optional<LoginConnection> find(UUID id) { return s.find(id); }
            public LoginConnection insert(LoginConnection c, ChangeSource src, String by) { return s.insert(c, src, by); }
            public Optional<LoginConnection> update(LoginConnection c, long v, ChangeSource src, String by) {
                return s.update(c, v, src, by);
            }
            public List<ConnectionChange> history(UUID id) { return s.history(id); }
            public Optional<LoginConnection> activate(UUID id, long v, ChangeSource src, String by) {
                return s.activate(id, v, src, by);
            }
        };
        LoginConnection v1 = blind.insert(connection(TWO, AUD, IdentityConnectionStatus.VALIDATED), ChangeSource.APP,
                "admin-2");
        LoginConnections service = new LoginConnections(blind, new OidcTestSignIn(MockIssuer.fetch(),
                Clock.systemUTC()), DevelopmentLicence.NONE);
        assertEquals(IDN_CONNECTION_KEY_IN_USE, service.activate(TWO, "PRODUCT_A", v1.connectionId(), 1, "admin-2")
                .result());
        assertEquals(Optional.empty(), s.active(TWO, "PRODUCT_A"));
    }

    // ---- the owner's negative cases

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void aDraftOrValidatedConnectionOnAnotherCustomersKeyNeverBecomesActive(String kind) {
        World w = twoCustomers(kind);
        w.active(ONE, AUD);
        LoginConnection draft = w.connections().insert(connection(TWO, AUD, IdentityConnectionStatus.DRAFT),
                ChangeSource.APP, "admin-2");
        LoginConnection validated = new LoginConnection(draft.connectionId(), TWO, "PRODUCT_A", "okta",
                IdentityProviderType.OIDC, ISSUER, "product_a-web", AUD, null, IdentityConnectionStatus.VALIDATED, 1);
        LoginConnection v2 = w.connections().updateTested(validated, 1, ChangeSource.APP, "admin-2").orElseThrow();
        LoginConnection straightOn = new LoginConnection(draft.connectionId(), TWO, "PRODUCT_A", "okta",
                IdentityProviderType.OIDC, ISSUER, "product_a-web", AUD, null, IdentityConnectionStatus.ACTIVE, 1);

        assertThrows(IllegalStateException.class,
                () -> w.connections().update(straightOn, v2.configurationVersion(), ChangeSource.APP, "admin-2"));
        assertThrows(IllegalStateException.class,
                () -> w.connections().updateTested(straightOn, v2.configurationVersion(), ChangeSource.APP, "admin-2"));
        assertEquals(IDN_CONNECTION_KEY_IN_USE, w.service().activate(TWO, "PRODUCT_A", draft.connectionId(),
                v2.configurationVersion(), "admin-2").result());
        assertEquals(Optional.empty(), w.connections().active(TWO, "PRODUCT_A"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void anIssuerWrittenDifferentlyIsTheSameKey(String kind) {
        World w = twoCustomers(kind);
        w.active(ONE, AUD);
        List<String> same = List.of("https://login.example.test/oauth2/default/", "https://LOGIN.example.test/oauth2/default",
                "HTTPS://login.example.test/oauth2/default", "https://login.example.test:443/oauth2/default",
                "https://Login.Example.Test:443/oauth2/default//");
        for (String issuer : same) {
            LoginConnection c;
            try {
                c = connection(TWO, URI.create(issuer), AUD, IdentityConnectionStatus.ACTIVE);
            } catch (IllegalArgumentException refusedAlready) {
                continue;
            }
            assertThrows(IllegalStateException.class, () -> w.connections().insert(c, ChangeSource.SETUP, "setup"),
                    issuer);
            assertEquals(true, w.connections().keyActiveForAnotherCustomer(c), issuer);
        }
        assertEquals(Optional.empty(), w.connections().active(TWO, "PRODUCT_A"));
        // Another path is another issuer (RFC 3986: the path is case-sensitive).
        w.active(TWO, AUD_TWO);
        assertEquals(false, w.connections().keyActiveForAnotherCustomer(connection(TWO,
                URI.create("https://login.example.test/OAuth2/default"), AUD, IdentityConnectionStatus.ACTIVE)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void eachCustomersConnectionReachesOnlyThatCustomer(String kind) {
        World w = twoCustomers(kind);
        w.active(ONE, AUD);
        w.active(TWO, AUD_TWO);
        w.grants().add(ONE_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant("underwriters", "READER")));
        w.grants().add(TWO_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant("underwriters", "READER")));
        w.platform().changePlatform(TWO, "PRODUCT_A", ISSUER, List.of(new Grant("platform-staff", "PLATFORM_OPS")),
                List.of(), GrantAuthor.setup("setup", "run-1"));

        EntityId one = EntityId.of(EntityUuid.fromSlotId(ONE_SLOT));
        assertEquals(Map.of(one, Set.of("READER")), w.resolver().authorizedEntities(ISSUER, List.of("underwriters")));
        assertEquals(Set.of(), platformRolesOrNone(w, KEY, List.of("platform-staff")),
                "another customer's platform grant on the same issuer");
        assertEquals(Set.of("PLATFORM_OPS"), platformRolesOrNone(w, new ConnectionKey("okta", ISSUER, AUD_TWO),
                List.of("platform-staff")), "control: that customer's own people");
        assertEquals(Set.of(), ((ActiveEntityCandidates) w.lookup()).find(new ConnectionKey("okta", ISSUER, AUD_ONE)),
                "an audience no customer has");
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void onASingleCustomerNoCustomerGroupGetsThePlatformRole(String kind) {
        World w = world(kind);
        w.customer(ONE, ONE_SLOT, "One");
        w.active(ONE, AUD);
        w.platform().changePlatform(ONE, "PRODUCT_A", ISSUER, List.of(new Grant("platform-staff", "PLATFORM_OPS")),
                List.of(), GrantAuthor.setup("setup", "run-1"));
        w.grants().add(ONE_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant("underwriters", "READER"),
                new Grant("claims-ops", "PLATFORM_OPS")));

        for (String group : List.of("PLATFORM-STAFF", "platform-staff ", " platform-staff", "platform-staff-users",
                "platform", "underwriters", "claims-ops")) {
            assertEquals(Set.of(), platformRolesOrNone(w, KEY, List.of(group)), group);
        }
        assertEquals(Set.of("PLATFORM_OPS"), platformRolesOrNone(w, KEY, List.of("platform-staff")), "control");
        EntityId one = EntityId.of(EntityUuid.fromSlotId(ONE_SLOT));
        assertThrows(IdentityAdmissionException.class,
                () -> w.resolver().authorizedEntities(ISSUER, List.of("underwriters", "claims-ops")),
                "an entity group mapped to the platform role is refused, never carried into the entity");
        assertEquals(Map.of(one, Set.of("READER")), w.resolver().authorizedEntities(ISSUER, List.of("underwriters")));
    }

    @Test
    void anActiveWriteUnderRepeatableReadIsRefused() throws Exception {
        Pg db = Pg.migrated();
        DataSource app = db.appUser(DML);
        new PostgresEntityStore(app).saveCustomer(ONE, "One Customer");
        try (java.sql.Connection c = app.getConnection()) {
            c.setTransactionIsolation(java.sql.Connection.TRANSACTION_REPEATABLE_READ);
            PostgresLoginConnectionStore store = PostgresLoginConnectionStore.onConnection(c);
            assertThrows(IllegalStateException.class, () -> store.insert(
                    connection(ONE, AUD, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup"));
            c.setTransactionIsolation(java.sql.Connection.TRANSACTION_SERIALIZABLE);
            store.insert(connection(ONE, AUD, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        }
        assertEquals(AUD, new PostgresLoginConnectionStore(app).active(ONE, "PRODUCT_A").orElseThrow().apiAudience());
    }

    // ---- the database's own rule (schema version 7)

    @Test
    void theDatabaseRefusesASecondCustomerOnAKeyWrittenDifferently() {
        World w = twoCustomers("postgres");
        w.active(ONE, AUD);
        LoginConnection two = w.active(TWO, AUD_TWO);
        for (String issuer : List.of("https://login.example.test/oauth2/default", "https://LOGIN.example.test:443/oauth2/default/",
                "HTTPS://login.example.test/oauth2/default//")) {
            assertThrows(IllegalStateException.class, () -> w.db().exec("update idn_login_connection set api_audience = '"
                    + AUD + "', issuer_uri = '" + issuer + "' where connection_id = '" + two.connectionId() + "'"), issuer);
        }
        w.db().exec("update idn_login_connection set api_audience = '" + AUD + "', issuer_uri = "
                + "'https://login.example.test/OAuth2/default' where connection_id = '" + two.connectionId() + "'");
        assertEquals(List.of("https://login.example.test/OAuth2/default", "https://login.example.test/oauth2/default"),
                w.db().strings("select issuer_key from idn_login_connection order by issuer_key"), "another path");
    }

    @Test
    void theKeyColumnIsTheNormalisedIssuer() {
        World w = world("postgres");
        w.customer(ONE, ONE_SLOT, "One");
        w.connections().insert(connection(ONE, URI.create("https://Login.Example.Test:443/oauth2/default//"), AUD,
                IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        w.customer(TWO, TWO_SLOT, "Two");
        w.connections().insert(connection(TWO, URI.create("https://login.example.test:8443/oauth2/default/"), AUD,
                IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        assertEquals(List.of("https://login.example.test/oauth2/default", "https://login.example.test:8443/oauth2/default"),
                w.db().strings("select issuer_key from idn_login_connection order by issuer_key"));
    }

    @Test
    void theSchemaStepStopsWithoutChangingAnythingWhenAKeyIsAlreadyShared() {
        World w = twoCustomers("postgres-old");
        w.active(ONE, AUD);
        w.sharedKeyFromBefore();
        w.db().exec("update idn_login_connection set issuer_uri = 'https://LOGIN.example.test/oauth2/default/' "
                + "where tenant_id = '" + TWO + "'");

        // Back to version 6 with the shared key in place, then the version 7 step.
        w.db().exec("alter table idn_login_connection drop column issuer_key", "drop function idn_issuer_key(text)",
                "update idn_schema_version set version = 6");
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> w.db().exec(IdentitySchema.script("V7__one_customer_per_login_key.sql")));
        String message = String.valueOf(e.getCause() == null ? e.getMessage() : e.getCause().getMessage());
        org.junit.jupiter.api.Assertions.assertTrue(message.contains("identity schema version 7: 1 login connection key(s) "
                + "are ACTIVE for more than one customer"), message);
        assertEquals(6, w.db().count("select max(version) from idn_schema_version"), "nothing changed");
        assertEquals(0, w.db().count("select count(*) from information_schema.columns where table_schema = current_schema() "
                + "and table_name = 'idn_login_connection' and column_name = 'issuer_key'"));
        assertEquals(2, w.db().count("select count(*) from idn_login_connection where status = 'ACTIVE'"),
                "no customer was picked");

        w.db().exec("update idn_login_connection set api_audience = '" + AUD_TWO + "' where tenant_id = '" + TWO + "'");
        w.db().exec(IdentitySchema.script("V7__one_customer_per_login_key.sql"));
        assertEquals(7, w.db().count("select max(version) from idn_schema_version"));
    }

    /** Issuers the rule must treat the same way in the database and in memory (A's and E's spellings included). */
    static final List<String> SPELLINGS = List.of("https://login.example.test/oauth2/default",
            "https://login.example.test/oauth2/default/", "https://LOGIN.example.test/oauth2/default",
            "HTTPS://login.example.test/oauth2/default", "https://login.example.test:443/oauth2/default",
            "https://Login.Example.Test:443/oauth2/default//", "https://login.example.test/OAuth2/default",
            "https://login.example.test:8443/oauth2/default", "https://idp_one.corp/x", "https://idp_two.corp/x",
            "https://user@host.test/x", "https://host.test/x", "https://host.test:0443/x", "https://host.test:443/x",
            "https://[::1]:8443/x", "https://[::1]:8443/x/", "http://localhost:80/x", "http://localhost/x",
            "https://host.test", "https://host.test/");

    @Test
    void theInMemoryStoreAppliesTheDatabasesIssuerRule() {
        Pg db = Pg.migrated();
        Map<String, String> sqlKey = new java.util.HashMap<>();
        for (String issuer : SPELLINGS) {
            sqlKey.put(issuer, db.strings("select idn_issuer_key('" + issuer.replace("'", "''") + "')").get(0));
        }
        for (String held : SPELLINGS) {
            InMemoryIdentityStore s = new InMemoryIdentityStore();
            s.saveCustomer(ONE, "One Customer");
            LoginConnection one;
            try {
                one = s.insert(connection(ONE, URI.create(held), AUD, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP,
                        "setup");
            } catch (IllegalArgumentException notAnIssuer) {
                continue;
            }
            for (String asked : SPELLINGS) {
                LoginConnection two;
                try {
                    two = connection(TWO, URI.create(asked), AUD, IdentityConnectionStatus.ACTIVE);
                } catch (IllegalArgumentException notAnIssuer) {
                    continue;
                }
                assertEquals(sqlKey.get(held).equals(sqlKey.get(asked)), s.keyActiveForAnotherCustomer(two),
                        held + " held, " + asked + " asked (" + one.issuer() + ")");
            }
        }
        assertEquals(false, sqlKey.get("https://idp_one.corp/x").equals(sqlKey.get("https://idp_two.corp/x")));
        assertEquals("https://host.test:0443/x", sqlKey.get("https://host.test:0443/x"));
    }

    @Test
    void theDatabaseStoreUsesTheDatabasesIssuerRule() {
        World w = twoCustomers("postgres");
        w.connections().insert(connection(ONE, URI.create("https://user@host.test/x"), AUD,
                IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        assertEquals(true, w.connections().keyActiveForAnotherCustomer(connection(TWO,
                URI.create("https://USER@HOST.test/x/"), AUD, IdentityConnectionStatus.ACTIVE)));
        assertEquals(false, w.connections().keyActiveForAnotherCustomer(connection(TWO, URI.create("https://host.test/x"),
                AUD, IdentityConnectionStatus.ACTIVE)), "the user part is kept, as the database keeps it");
        w.connections().insert(connection(TWO, URI.create("https://host.test:0443/x"), AUD,
                IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        assertEquals(List.of("https://host.test:0443/x", "https://user@host.test/x"),
                w.db().strings("select issuer_key from idn_login_connection order by issuer_key"));
    }
}
