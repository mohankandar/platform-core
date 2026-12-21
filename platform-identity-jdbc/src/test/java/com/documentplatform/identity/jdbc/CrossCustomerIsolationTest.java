package com.documentplatform.identity.jdbc;

import com.documentplatform.identity.IdentityConnectionStatus;
import com.documentplatform.identity.IdentityProviderType;
import com.documentplatform.identity.admission.AdmissionSettings;
import com.documentplatform.identity.admission.ConnectionKey;
import com.documentplatform.identity.admission.EntityId;
import com.documentplatform.identity.admission.EntityMembershipResolver;
import com.documentplatform.identity.admission.EntityRoleCatalog;
import com.documentplatform.identity.admission.IdentityAdmissionException;
import com.documentplatform.identity.admission.PlatformGroupAuthorization;
import com.documentplatform.identity.signin.DevelopmentLicence;
import com.documentplatform.identity.signin.OidcTestSignIn;
import com.documentplatform.identity.store.ChangeSource;
import com.documentplatform.identity.store.ConnectionOutcome;
import com.documentplatform.identity.store.LoginConnection;
import com.documentplatform.identity.store.LoginConnections;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;
import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * D-046, verified independently of the fix's own tests: one customer's people never reach another customer's entities
 * or a platform role through a login connection key (provider, issuer, audience) that two customers share, through a
 * group of the same name, or through a store that cannot be read. Made-up customers, slots and groups only.
 *
 * <p>Where the fix makes a state impossible (a second customer's ACTIVE connection on a key), the test records that the
 * state was refused, then checks what a reader does with the same rows written as older data would be.
 */
class CrossCustomerIsolationTest {

    private static final String PRODUCT = "PRODUCT_A";
    private static final String ALPHA = "TEN-ALPHA";
    private static final String BETA = "TEN-BETA";
    private static final URI HUB = URI.create("https://hub.example.test/realms/shared");
    private static final String PROVIDER = "hub";
    private static final String AUDIENCE = "doc-api";
    private static final ConnectionKey KEY = new ConnectionKey(PROVIDER, HUB, AUDIENCE);
    private static final UUID ALPHA_1 = UUID.fromString("00000000-0000-4000-8000-00000000a001");
    private static final UUID BETA_1 = UUID.fromString("00000000-0000-4000-8000-00000000b001");

    private static final EntityRoleCatalog ROLES = new EntityRoleCatalog() {
        @Override
        public Optional<String> canonicalEntityRole(String name) {
            return Set.of("REVIEWER", "PLATFORM_OPS").contains(name) ? Optional.of(name) : Optional.empty();
        }

        @Override
        public boolean isPlatformRole(String role) {
            return role.equals("PLATFORM_OPS");
        }
    };

    /** Two customers, one ACTIVE entity each, a same-named group "reviewers" in both, "ops-staff" in both. */
    private static Pg world() {
        Pg db = Pg.migrated();
        db.exec("insert into idn_customer (tenant_id, name) values ('" + ALPHA + "', 'Alpha Test Co'), ('" + BETA
                        + "', 'Beta Test Co')",
                "insert into idn_entity (slot_id, entity_uuid, tenant_id, status, display_name, activated_by, "
                        + "activated_at) values ('ENT-ALPHA-1', '" + ALPHA_1 + "', '" + ALPHA + "', 'ACTIVE', "
                        + "'Alpha One', 'setup', now()), ('ENT-BETA-1', '" + BETA_1 + "', '" + BETA + "', 'ACTIVE', "
                        + "'Beta One', 'setup', now())",
                "insert into idn_group_grant (slot_id, product_code, issuer_uri, external_group, role) values "
                        + "('ENT-ALPHA-1', '" + PRODUCT + "', '" + HUB + "', '" + G("reviewers") + "', 'REVIEWER'), "
                        + "('ENT-BETA-1', '" + PRODUCT + "', '" + HUB + "', '" + G("reviewers") + "', 'REVIEWER'), "
                        + "('ENT-BETA-1', '" + PRODUCT + "', '" + HUB + "', '" + G("ops-staff") + "', 'REVIEWER')",
                "insert into idn_platform_grant (tenant_id, product_code, issuer_uri, external_group, role) values "
                        + "('" + ALPHA + "', '" + PRODUCT + "', '" + HUB + "', '" + G("ops-staff") + "', 'PLATFORM_OPS')");
        return db;
    }

    /**
     * A grant's group as the stores keep it: with identity's stored-group mark where the code has one (D-053, 1.4.1),
     * as written before otherwise. Grants written here with SQL then mean the same on both versions.
     */
    private static String G(String group) {
        try {
            Class<?> stored = Class.forName("com.documentplatform.identity.jdbc.StoredGroup");
            java.lang.reflect.Method of = stored.getDeclaredMethod("of", String.class);
            of.setAccessible(true);
            return (String) of.invoke(null, group);
        } catch (ClassNotFoundException before) {
            return group;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static LoginConnection connection(String tenant, URI issuer, IdentityConnectionStatus status) {
        return new LoginConnection(UUID.randomUUID(), tenant, PRODUCT, PROVIDER, IdentityProviderType.OIDC, issuer,
                "browser-client", AUDIENCE, null, status, 1);
    }

    private static final Map<Pg, DataSource> APP = new java.util.concurrent.ConcurrentHashMap<>();

    /** The runtime login of this database (one per database: the role is named after its schema). */
    private static DataSource app(Pg db) {
        return APP.computeIfAbsent(db, d -> d.appUser("select, insert, update, delete"));
    }

    /**
     * Both customers end up with an ACTIVE connection on {@link #KEY}: through the store if it lets that happen, else as
     * rows written directly (older data). Returns how the second one got there.
     */
    private static String bothActiveOnOneKey(Pg db) {
        PostgresLoginConnectionStore store = new PostgresLoginConnectionStore(app(db));
        store.insert(connection(ALPHA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        try {
            store.insert(connection(BETA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
            return "the store accepted it";
        } catch (RuntimeException refused) {
            // the store refuses: write it as older data would be
        }
        asOlderData(db);
        try {
            db.exec("insert into idn_login_connection (connection_id, tenant_id, product_code, provider_id, "
                    + "provider_type, issuer_uri, browser_client_id, api_audience, status, configuration_version) "
                    + "values ('" + UUID.randomUUID() + "', '" + BETA + "', '" + PRODUCT + "', '" + PROVIDER
                    + "', 'OIDC', '" + HUB + "', 'browser-client', '" + AUDIENCE + "', 'ACTIVE', 1)");
            return "the store refused it; written directly";
        } catch (RuntimeException refused) {
            return "refused by the store and by the database";
        }
    }

    /**
     * Older data: drops the database's own one-customer-per-key index if the schema has one (identity V7), so a reader can
     * be checked against rows an earlier version could hold. Used only after the store itself was tried.
     */
    private static void asOlderData(Pg db) {
        db.exec("drop index if exists idn_login_connection_one_key");
    }

    private static boolean refusedOrEmpty(Supplier<? extends Map<?, ?>> call, List<String> seen) {
        try {
            Map<?, ?> got = call.get();
            seen.add("answered " + got);
            return got.isEmpty();
        } catch (IdentityAdmissionException e) {
            seen.add("refused " + e.reason());
            return true;
        }
    }

    @Test
    void aPersonBehindAKeyTwoCustomersShareIsAdmittedToNeitherCustomer() {
        Pg db = world();
        String how = bothActiveOnOneKey(db);
        PostgresIdentityLookup lookup = new PostgresIdentityLookup(app(db), PRODUCT);
        EntityMembershipResolver resolver = new EntityMembershipResolver(lookup, lookup, ROLES,
                new AdmissionSettings(true, true, PROVIDER, AUDIENCE));
        List<String> seen = new ArrayList<>();
        if (how.startsWith("refused by the store and")) {
            Map<EntityId, Set<String>> got = resolver.authorizedEntities(HUB, List.of("reviewers"));
            assertEquals(Set.of(EntityId.of(ALPHA_1)), got.keySet(), "only the one customer on the key: " + got);
            return;
        }
        assertTrue(refusedOrEmpty(() -> resolver.authorizedEntities(HUB, List.of("reviewers")), seen),
                "same-named group on a shared key must admit to no entity (" + how + "): " + seen);
        Set<EntityId> candidates = lookup.find(KEY);
        assertTrue(candidates == null || candidates.isEmpty()
                        || !(candidates.contains(EntityId.of(ALPHA_1)) && candidates.contains(EntityId.of(BETA_1))),
                "the candidates never span two customers: " + candidates);
        Map<EntityId, Map<String, Set<String>>> grants = lookup.activeGrants(KEY);
        assertTrue(grants == null || grants.isEmpty()
                        || !(grants.containsKey(EntityId.of(ALPHA_1)) && grants.containsKey(EntityId.of(BETA_1))),
                "the grants never span two customers: " + grants);
    }

    @Test
    void noPlatformRoleThroughAKeyTwoCustomersShareEvenWhenOnlyOneHoldsPlatformGrants() {
        Pg db = world();
        String how = bothActiveOnOneKey(db);
        PostgresIdentityLookup lookup = new PostgresIdentityLookup(app(db), PRODUCT);
        PlatformGroupAuthorization platform = new PlatformGroupAuthorization(ROLES, lookup);
        if (how.startsWith("refused by the store and")) return; // the state cannot exist; the single case is below
        List<String> seen = new ArrayList<>();
        try {
            Set<String> roles = platform.platformRoles(KEY, List.of("ops-staff"));
            seen.add("answered " + roles);
            assertTrue(roles.isEmpty(), "a Beta person's 'ops-staff' must not carry Alpha's platform role (" + how
                    + "): " + seen);
        } catch (IdentityAdmissionException refused) {
            seen.add("refused " + refused.reason());
        }
    }

    @Test
    void aCustomerGroupNamedLikeTheStaffGroupGivesNoPlatformRole() {
        Pg db = world();
        PostgresLoginConnectionStore store = new PostgresLoginConnectionStore(app(db));
        store.insert(connection(BETA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        PostgresIdentityLookup lookup = new PostgresIdentityLookup(app(db), PRODUCT);
        PlatformGroupAuthorization platform = new PlatformGroupAuthorization(ROLES, lookup);
        assertEquals(Set.of(), platform.platformRoles(KEY, List.of("ops-staff", "reviewers")),
                "Beta's own 'ops-staff' is an entity group; the platform grant named so is Alpha's");

        Pg control = world();
        new PostgresLoginConnectionStore(app(control))
                .insert(connection(ALPHA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        PostgresIdentityLookup alpha = new PostgresIdentityLookup(app(control), PRODUCT);
        assertEquals(Set.of("PLATFORM_OPS"), new PlatformGroupAuthorization(ROLES, alpha)
                .platformRoles(KEY, List.of("ops-staff")), "control: Alpha alone on the key keeps its platform role");
    }

    @Test
    void activatingASecondCustomersConnectionOnAKeyActiveForAnotherIsRefused() {
        Pg db = world();
        DataSource ds = app(db);
        PostgresLoginConnectionStore store = new PostgresLoginConnectionStore(ds);
        LoginConnection alpha = store.insert(connection(ALPHA, HUB, IdentityConnectionStatus.ACTIVE),
                ChangeSource.SETUP, "setup");
        LoginConnection betaDraft = store.insert(connection(BETA, HUB, IdentityConnectionStatus.VALIDATED),
                ChangeSource.APP, "it-admin");

        LoginConnections connections = new LoginConnections(store, new OidcTestSignIn((uri, max, local) -> {
            throw new IOException("no issuer in this test");
        }, Clock.systemUTC()), DevelopmentLicence.NONE);
        ConnectionOutcome outcome = connections.activate(BETA, PRODUCT, betaDraft.connectionId(),
                betaDraft.configurationVersion(), "it-admin");
        assertFalse(store.active(BETA, PRODUCT).isPresent(), "through LoginConnections: " + outcome);

        try {
            Optional<LoginConnection> direct = store.activate(betaDraft.connectionId(),
                    store.find(betaDraft.connectionId()).orElseThrow().configurationVersion(), ChangeSource.APP,
                    "it-admin");
            assertTrue(direct.isEmpty(), "the store itself activated it: " + direct);
        } catch (RuntimeException refused) {
            // refused by the store or the database
        }
        assertFalse(store.active(BETA, PRODUCT).isPresent(), "through the store");
        assertEquals(alpha.connectionId(), store.active(ALPHA, PRODUCT).orElseThrow().connectionId(),
                "Alpha's connection stays ACTIVE");
    }

    @Test
    void rollingBackOntoAKeyActiveForAnotherIsRefused() {
        Pg db = world();
        PostgresLoginConnectionStore store = new PostgresLoginConnectionStore(app(db));
        URI own = URI.create("https://beta-idp.example.test/realms/beta");
        // Beta was on the hub first, then moved to its own login system.
        store.insert(connection(BETA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        LoginConnection moved = store.insert(connection(BETA, own, IdentityConnectionStatus.VALIDATED),
                ChangeSource.APP, "it-admin");
        store.activate(moved.connectionId(), moved.configurationVersion(), ChangeSource.APP, "it-admin");
        // Now Alpha takes the hub key.
        store.insert(connection(ALPHA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");

        try {
            store.rollback(BETA, PRODUCT, ChangeSource.APP, "it-admin");
        } catch (RuntimeException refused) {
            // refused by the store or the database
        }
        Optional<LoginConnection> betaActive = store.active(BETA, PRODUCT);
        assertTrue(betaActive.isEmpty() || !betaActive.get().issuer().equals(HUB),
                "a rollback brought Beta back onto the key Alpha holds: " + betaActive);
    }

    @Test
    void theSetupPathRefusesASecondCustomerOnAKeyActiveForAnother() {
        Pg db = world();
        String how = bothActiveOnOneKey(db);
        assertFalse(how.equals("the store accepted it"), "store.insert made Beta ACTIVE on the key Alpha holds");
    }

    /**
     * The race A named (22:00): a second customer's connection that becomes ACTIVE between a guard and the read. Beta's
     * row is switched ACTIVE and back as fast as the database allows while people sign in; no answer may ever hold
     * Beta's entity, and no platform role but Alpha's own may come out.
     */
    @Test
    void aSecondCustomerSwitchedOnAndOffDuringSignInsNeverCrosses() throws Exception {
        Pg db = world();
        new PostgresLoginConnectionStore(app(db))
                .insert(connection(ALPHA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        UUID beta = UUID.randomUUID();
        db.exec("insert into idn_login_connection (connection_id, tenant_id, product_code, provider_id, provider_type, "
                + "issuer_uri, browser_client_id, api_audience, status, configuration_version) values ('" + beta
                + "', '" + BETA + "', '" + PRODUCT + "', '" + PROVIDER + "', 'OIDC', '" + HUB + "', 'browser-client', '"
                + AUDIENCE + "', 'DISABLED', 1)");
        asOlderData(db);
        PostgresIdentityLookup lookup = new PostgresIdentityLookup(app(db), PRODUCT);
        EntityMembershipResolver resolver = new EntityMembershipResolver(lookup, lookup, ROLES,
                new AdmissionSettings(true, true, PROVIDER, AUDIENCE));
        AtomicBoolean stop = new AtomicBoolean();
        java.util.concurrent.atomic.AtomicInteger flips = new java.util.concurrent.atomic.AtomicInteger();
        Thread flipper = new Thread(() -> {
            try (java.sql.Connection c = db.owner.getConnection(); java.sql.Statement st = c.createStatement()) {
                while (!stop.get()) {
                    st.execute("update idn_login_connection set status = 'ACTIVE' where connection_id = '" + beta + "'");
                    st.execute("update idn_login_connection set status = 'DISABLED' where connection_id = '" + beta
                            + "'");
                    flips.incrementAndGet();
                }
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
        });
        flipper.start();
        List<String> crossings = new ArrayList<>();
        int refused = 0;
        int admitted = 0;
        try {
            long until = System.nanoTime() + Duration.ofSeconds(8).toNanos();
            while (System.nanoTime() < until && crossings.size() < 5) {
                try {
                    Map<EntityId, Set<String>> got = resolver.authorizedEntities(HUB, List.of("reviewers"));
                    if (got.containsKey(EntityId.of(BETA_1))) crossings.add("entities " + got.keySet());
                    else admitted++;
                } catch (IdentityAdmissionException e) {
                    refused++;
                }
            }
        } finally {
            stop.set(true);
            flipper.join(5000);
        }
        assertEquals(List.of(), crossings, "answers holding Beta's entity while Beta was switched on and off ("
                + admitted + " admitted, " + refused + " refused)");
        assertTrue(admitted + refused > 50, "too few sign-ins to say anything: " + (admitted + refused));
        assertTrue(flips.get() > 50, "Beta's connection was switched too rarely to say anything: " + flips.get());
    }

    @Test
    void anUnreadableStoreRefusesAdmissionAndPlatformRoles() {
        Pg db = world();
        new PostgresLoginConnectionStore(app(db))
                .insert(connection(ALPHA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        PGSimpleDataSource wrong = new PGSimpleDataSource();
        wrong.setURL("jdbc:postgresql://127.0.0.1:1/none");
        wrong.setUser("nobody");
        wrong.setPassword("not-the-password");
        wrong.setConnectTimeout(2);
        PostgresIdentityLookup down = new PostgresIdentityLookup(wrong, PRODUCT);
        EntityMembershipResolver resolver = new EntityMembershipResolver(down, down, ROLES,
                new AdmissionSettings(false, true, PROVIDER, AUDIENCE));
        try {
            Map<EntityId, Set<String>> got = resolver.authorizedEntities(HUB, List.of("reviewers"));
            fail("admitted with an unreachable store: " + got);
        } catch (IdentityAdmissionException refused) {
            // refused
        }
        try {
            Set<String> roles = new PlatformGroupAuthorization(ROLES, down).platformRoles(KEY, List.of("ops-staff"));
            fail("platform roles with an unreachable store: " + roles);
        } catch (IdentityAdmissionException refused) {
            // refused
        }

        db.exec("revoke select on all tables in schema " + db.schema + " from " + db.schema + "_app");
        PostgresIdentityLookup blind = new PostgresIdentityLookup(app(db), PRODUCT);
        EntityMembershipResolver blindResolver = new EntityMembershipResolver(blind, blind, ROLES,
                new AdmissionSettings(false, true, PROVIDER, AUDIENCE));
        try {
            Map<EntityId, Set<String>> got = blindResolver.authorizedEntities(HUB, List.of("reviewers"));
            fail("admitted by a login that may not read the grants: " + got);
        } catch (IdentityAdmissionException refused) {
            // refused
        }
    }

    @Test
    void anUnknownKeyOrNoMatchingMembershipAdmitsNothing() {
        Pg db = world();
        new PostgresLoginConnectionStore(app(db))
                .insert(connection(ALPHA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        PostgresIdentityLookup lookup = new PostgresIdentityLookup(app(db), PRODUCT);
        EntityMembershipResolver resolver = new EntityMembershipResolver(lookup, lookup, ROLES,
                new AdmissionSettings(false, true, PROVIDER, AUDIENCE));
        assertEquals(Map.of(), resolver.authorizedEntities(URI.create("https://other.example.test/realms/x"),
                List.of("reviewers")), "unknown issuer");
        assertEquals(Map.of(), resolver.authorizedEntities(HUB, List.of()), "no groups");
        assertEquals(Map.of(), resolver.authorizedEntities(HUB, List.of("Reviewers", "reviewers ")),
                "a group name is matched exactly");
        EntityMembershipResolver otherAudience = new EntityMembershipResolver(lookup, lookup, ROLES,
                new AdmissionSettings(false, true, PROVIDER, "other-api"));
        assertEquals(Map.of(), otherAudience.authorizedEntities(HUB, List.of("reviewers")), "another audience");
        assertEquals(Set.of(EntityId.of(ALPHA_1)), resolver.authorizedEntities(HUB, List.of("reviewers")).keySet(),
                "control: Alpha's person reaches Alpha's entity");
    }

    // ---- owner 22:07: the further negative cases ----

    /** What a person in the given groups gets: the entities, or "refused" (never both customers). */
    private static Set<EntityId> admitted(PostgresIdentityLookup lookup, URI issuer, List<String> groups) {
        try {
            return new EntityMembershipResolver(lookup, lookup, ROLES, new AdmissionSettings(false, true, PROVIDER,
                    AUDIENCE)).authorizedEntities(issuer, groups).keySet();
        } catch (IdentityAdmissionException refused) {
            return Set.of();
        }
    }

    /** Creating a second customer's connection on a key another customer holds: never ACTIVE, nothing moves. */
    @Test
    void creatingASecondCustomersConnectionOnAKeyActiveForAnotherLeavesItInactive() {
        Pg db = world();
        PostgresLoginConnectionStore store = new PostgresLoginConnectionStore(app(db));
        store.insert(connection(ALPHA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        for (IdentityConnectionStatus status : List.of(IdentityConnectionStatus.DRAFT,
                IdentityConnectionStatus.VALIDATED, IdentityConnectionStatus.ACTIVE)) {
            try {
                store.insert(connection(BETA, HUB, status), ChangeSource.APP, "it-admin");
            } catch (RuntimeException refused) {
                // refused: fine
            }
            assertFalse(store.active(BETA, PRODUCT).isPresent(), "creating Beta's connection as " + status
                    + " made it ACTIVE on Alpha's key");
            PostgresIdentityLookup lookup = new PostgresIdentityLookup(app(db), PRODUCT);
            assertEquals(Set.of(EntityId.of(ALPHA_1)), admitted(lookup, HUB, List.of("reviewers")),
                    "after creating Beta's connection as " + status + ": Alpha's people reach Alpha's entity only");
        }
    }

    /** Modifying a connection onto a key another customer holds, or straight to ACTIVE, is refused by the store. */
    @Test
    void modifyingAConnectionOntoAKeyActiveForAnotherIsRefused() {
        Pg db = world();
        PostgresLoginConnectionStore store = new PostgresLoginConnectionStore(app(db));
        URI own = URI.create("https://beta-idp.example.test/realms/beta");
        store.insert(connection(ALPHA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        LoginConnection beta = store.insert(connection(BETA, own, IdentityConnectionStatus.ACTIVE),
                ChangeSource.SETUP, "setup");

        LoginConnection ontoHub = new LoginConnection(beta.connectionId(), BETA, PRODUCT, PROVIDER,
                IdentityProviderType.OIDC, HUB, "browser-client", AUDIENCE, null, IdentityConnectionStatus.ACTIVE,
                beta.configurationVersion());
        for (String how : List.of("update", "updateTested")) {
            long version = store.find(beta.connectionId()).orElseThrow().configurationVersion();
            try {
                if (how.equals("update")) store.update(ontoHub, version, ChangeSource.APP, "it-admin");
                else store.updateTested(ontoHub, version, ChangeSource.APP, "it-admin");
            } catch (RuntimeException refused) {
                // refused: fine
            }
            assertEquals(own, store.active(BETA, PRODUCT).orElseThrow().issuer(),
                    "store." + how + " moved Beta's ACTIVE connection onto Alpha's key");
        }

        Pg db2 = world();
        PostgresLoginConnectionStore store2 = new PostgresLoginConnectionStore(app(db2));
        store2.insert(connection(ALPHA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        LoginConnection draft = store2.insert(connection(BETA, HUB, IdentityConnectionStatus.VALIDATED),
                ChangeSource.APP, "it-admin");
        LoginConnection straightToActive = new LoginConnection(draft.connectionId(), BETA, PRODUCT, PROVIDER,
                IdentityProviderType.OIDC, HUB, "browser-client", AUDIENCE, null, IdentityConnectionStatus.ACTIVE,
                draft.configurationVersion());
        try {
            store2.update(straightToActive, draft.configurationVersion(), ChangeSource.APP, "it-admin");
        } catch (RuntimeException refused) {
            // refused: fine
        }
        assertFalse(store2.active(BETA, PRODUCT).isPresent(), "store.update set Beta ACTIVE on Alpha's key");
    }

    /**
     * The same login key written another way: the issuer with a trailing slash, its host or scheme in capitals, the
     * default port. A second customer may not hold any of them while another customer holds the key.
     */
    @Test
    void issuerVariantsOfAKeyActiveForAnotherAreRefusedAsTheSameKey() {
        List<String> accepted = new ArrayList<>();
        for (String variant : List.of("https://hub.example.test/realms/shared/",
                "https://HUB.EXAMPLE.TEST/realms/shared", "HTTPS://hub.example.test/realms/shared",
                "https://hub.example.test:443/realms/shared")) {
            Pg db = world();
            PostgresLoginConnectionStore store = new PostgresLoginConnectionStore(app(db));
            store.insert(connection(ALPHA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
            try {
                store.insert(connection(BETA, URI.create(variant), IdentityConnectionStatus.ACTIVE),
                        ChangeSource.SETUP, "setup");
            } catch (RuntimeException refused) {
                // refused: fine
            }
            LoginConnection draft = null;
            if (store.active(BETA, PRODUCT).isEmpty()) {
                try {
                    draft = store.insert(connection(BETA, URI.create(variant), IdentityConnectionStatus.VALIDATED),
                            ChangeSource.APP, "it-admin");
                    store.activate(draft.connectionId(), draft.configurationVersion(), ChangeSource.APP, "it-admin");
                } catch (RuntimeException refused) {
                    // refused: fine
                }
            }
            if (store.active(BETA, PRODUCT).isPresent()) accepted.add(variant);
            // whatever the store did: a hub person never reaches both customers
            PostgresIdentityLookup lookup = new PostgresIdentityLookup(app(db), PRODUCT);
            for (URI issuer : List.of(HUB, URI.create(variant))) {
                Set<EntityId> got = admitted(lookup, issuer, List.of("reviewers"));
                assertFalse(got.contains(EntityId.of(BETA_1)) && got.contains(EntityId.of(ALPHA_1)),
                        "both customers through " + issuer + ": " + got);
                assertFalse(issuer.equals(HUB) && got.contains(EntityId.of(BETA_1)),
                        "a token of Alpha's issuer reached Beta's entity: " + got);
            }
        }
        assertEquals(List.of(), accepted, "Beta made ACTIVE on a variant of the key Alpha holds");
    }

    /**
     * Tenant mapping: grants count only through the entity's own customer's ACTIVE connection. Beta's grants on the hub
     * issuer, Beta's platform grant there and a connection for a customer that does not exist give Alpha's people
     * nothing of Beta's.
     */
    @Test
    void grantsCountOnlyThroughTheirOwnCustomersConnection() {
        Pg db = world();
        db.exec("insert into idn_platform_grant (tenant_id, product_code, issuer_uri, external_group, role) values "
                + "('" + BETA + "', '" + PRODUCT + "', '" + HUB + "', '" + G("beta-staff") + "', 'PLATFORM_OPS')");
        PostgresLoginConnectionStore store = new PostgresLoginConnectionStore(app(db));
        store.insert(connection(ALPHA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        PostgresIdentityLookup lookup = new PostgresIdentityLookup(app(db), PRODUCT);
        // Beta has grants on the hub issuer (world()) but no connection on it
        assertEquals(Set.of(EntityId.of(ALPHA_1)), admitted(lookup, HUB, List.of("reviewers", "ops-staff")),
                "Beta's grants on the hub issuer reached through Alpha's connection");
        assertEquals(Set.of(), new PlatformGroupAuthorization(ROLES, lookup).platformRoles(KEY,
                List.of("beta-staff")), "Beta's platform grant given to a person behind Alpha's connection");

        boolean ghostStored;
        try {
            store.insert(connection("TEN-GHOST", HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
            ghostStored = true;
        } catch (RuntimeException refused) {
            ghostStored = false;
        }
        assertFalse(ghostStored, "a connection was stored for a customer that does not exist");
        assertEquals(Set.of(EntityId.of(ALPHA_1)), admitted(lookup, HUB, List.of("reviewers")),
                "after the unknown customer's connection: Alpha's people reach Alpha's entity only");

        // an entity whose customer is changed under its grants stops being reachable by the old customer's people
        db.exec("update idn_entity set tenant_id = '" + BETA + "' where slot_id = 'ENT-ALPHA-1'");
        assertFalse(admitted(lookup, HUB, List.of("reviewers")).contains(EntityId.of(ALPHA_1)),
                "an entity moved to Beta still reached through Alpha's connection");
    }

    /**
     * Staff escalation on an installation with one customer: a customer group named like the staff group, and a
     * customer-side (entity) grant claiming a platform role, give no platform role; only the platform grant does.
     */
    @Test
    void noStaffRoleFromCustomerSideGrantsOnASingleCustomerInstallation() {
        Pg db = Pg.migrated();
        db.exec("insert into idn_customer (tenant_id, name) values ('" + ALPHA + "', 'Alpha Test Co')",
                "insert into idn_entity (slot_id, entity_uuid, tenant_id, status, display_name, activated_by, "
                        + "activated_at) values ('ENT-ALPHA-1', '" + ALPHA_1 + "', '" + ALPHA + "', 'ACTIVE', "
                        + "'Alpha One', 'setup', now())",
                "insert into idn_group_grant (slot_id, product_code, issuer_uri, external_group, role) values "
                        + "('ENT-ALPHA-1', '" + PRODUCT + "', '" + HUB + "', '" + G("ops-staff-users") + "', 'REVIEWER'), "
                        + "('ENT-ALPHA-1', '" + PRODUCT + "', '" + HUB + "', '" + G("reviewers") + "', 'PLATFORM_OPS')",
                "insert into idn_platform_grant (tenant_id, product_code, issuer_uri, external_group, role) values "
                        + "('" + ALPHA + "', '" + PRODUCT + "', '" + HUB + "', '" + G("ops-staff") + "', 'PLATFORM_OPS')");
        new PostgresLoginConnectionStore(app(db))
                .insert(connection(ALPHA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
        PostgresIdentityLookup lookup = new PostgresIdentityLookup(app(db), PRODUCT);
        PlatformGroupAuthorization platform = new PlatformGroupAuthorization(ROLES, lookup);

        assertEquals(Set.of(), platform.platformRoles(KEY, List.of("ops-staff-users", "OPS-STAFF", "ops-staff ",
                "reviewers")), "a customer group named like the staff group, or an entity grant, gave a platform role");
        try {
            Map<EntityId, Set<String>> got = new EntityMembershipResolver(lookup, lookup, ROLES,
                    new AdmissionSettings(false, true, PROVIDER, AUDIENCE)).authorizedEntities(HUB,
                    List.of("reviewers"));
            got.values().forEach(roles -> assertFalse(roles.contains("PLATFORM_OPS"),
                    "an entity grant carried the platform role into the entity: " + got));
        } catch (IdentityAdmissionException refused) {
            // refused: fine
        }
        assertEquals(Set.of("PLATFORM_OPS"), platform.platformRoles(KEY, List.of("ops-staff")),
                "control: the platform grant itself gives the staff role");
    }

    /**
     * The database itself, for anyone who writes it directly (the schema owner included): a second customer's ACTIVE
     * connection on a key another customer holds, in any spelling of the issuer, is refused when it is written.
     */
    @Test
    void theDatabaseRefusesASecondCustomerOnAKeyEvenByDirectSql() {
        List<String> stored = new ArrayList<>();
        for (String issuer : List.of(HUB.toString(), "https://hub.example.test/realms/shared/",
                "https://HUB.EXAMPLE.TEST/realms/shared", "HTTPS://hub.example.test/realms/shared",
                "https://hub.example.test:443/realms/shared")) {
            Pg db = world();
            new PostgresLoginConnectionStore(app(db))
                    .insert(connection(ALPHA, HUB, IdentityConnectionStatus.ACTIVE), ChangeSource.SETUP, "setup");
            UUID beta = UUID.randomUUID();
            String values = "('" + beta + "', '" + BETA + "', '" + PRODUCT + "', '" + PROVIDER + "', 'OIDC', '" + issuer
                    + "', 'browser-client', '" + AUDIENCE + "', ";
            String insert = "insert into idn_login_connection (connection_id, tenant_id, product_code, provider_id, "
                    + "provider_type, issuer_uri, browser_client_id, api_audience, status, configuration_version) values ";
            try {
                db.exec(insert + values + "'ACTIVE', 1)");
                stored.add("insert ACTIVE " + issuer);
            } catch (RuntimeException refused) {
                // refused by the database: fine
            }
            try {
                db.exec(insert + values.replace(beta.toString(), UUID.randomUUID().toString()) + "'DISABLED', 1)");
                db.exec("update idn_login_connection set status = 'ACTIVE' where tenant_id = '" + BETA + "'");
                stored.add("update to ACTIVE " + issuer);
            } catch (RuntimeException refused) {
                // refused by the database: fine
            }
        }
        assertEquals(List.of(), stored, "the database stored a second customer ACTIVE on the key Alpha holds");
    }
}
