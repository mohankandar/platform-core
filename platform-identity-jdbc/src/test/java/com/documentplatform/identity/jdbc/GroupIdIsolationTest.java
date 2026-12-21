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
import com.documentplatform.identity.mapping.Grant;
import com.documentplatform.identity.store.ChangeSource;
import com.documentplatform.identity.store.GrantAuthor;
import com.documentplatform.identity.store.LoginConnection;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * D-053, verified independently of the fix's own tests: grants match permanent group IDs only. A grant row from
 * before (written with SQL, as older versions stored it) gives nothing, whatever its text; IDs written through the
 * store give their roles, exactly; the store refuses names, paths and DNs. Made-up customers, groups and IDs only.
 */
class GroupIdIsolationTest {

    private static final String PRODUCT = "PRODUCT_A";
    private static final String ALPHA = "TEN-ALPHA";
    private static final URI HUB = URI.create("https://hub.example.test/realms/alpha");
    private static final String PROVIDER = "hub";
    private static final String AUDIENCE = "doc-api";
    private static final ConnectionKey KEY = new ConnectionKey(PROVIDER, HUB, AUDIENCE);
    private static final UUID ALPHA_1 = UUID.fromString("00000000-0000-4000-8000-00000000a001");
    private static final UUID ALPHA_2 = UUID.fromString("00000000-0000-4000-8000-00000000a002");
    private static final String ADMINS_ID = "0f1e2d3c-4b5a-4968-8776-a5b4c3d2e1f0";
    private static final String OPS_ID = "9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d";
    private static final String OTHER_ID = "11111111-2222-4333-8444-555555555555";

    private static final EntityRoleCatalog ROLES = new EntityRoleCatalog() {
        @Override
        public Optional<String> canonicalEntityRole(String name) {
            return Set.of("REVIEWER", "ADMIN", "PLATFORM_OPS").contains(name) ? Optional.of(name) : Optional.empty();
        }

        @Override
        public boolean isPlatformRole(String role) {
            return role.equals("PLATFORM_OPS");
        }
    };

    private static final Map<Pg, DataSource> APP = new java.util.concurrent.ConcurrentHashMap<>();

    /** The runtime login of this database (one per database: the role is named after its schema). */
    private static DataSource app(Pg db) {
        return APP.computeIfAbsent(db, d -> d.appUser("select, insert, update, delete"));
    }

    /** One customer, two ACTIVE entities, an ACTIVE connection on HUB. */
    private static Pg world() {
        Pg db = Pg.migrated();
        db.exec("insert into idn_customer (tenant_id, name) values ('" + ALPHA + "', 'Alpha Test Co')",
                "insert into idn_entity (slot_id, entity_uuid, tenant_id, status, display_name, activated_by, "
                        + "activated_at) values ('ENT-ALPHA-1', '" + ALPHA_1 + "', '" + ALPHA + "', 'ACTIVE', "
                        + "'Alpha One', 'setup', now()), ('ENT-ALPHA-2', '" + ALPHA_2 + "', '" + ALPHA
                        + "', 'ACTIVE', 'Alpha Two', 'setup', now())");
        new PostgresLoginConnectionStore(app(db)).insert(
                new LoginConnection(UUID.randomUUID(), ALPHA, PRODUCT, PROVIDER, IdentityProviderType.OIDC, HUB,
                        "browser-client", AUDIENCE, null, IdentityConnectionStatus.ACTIVE, 1),
                ChangeSource.SETUP, "setup");
        return db;
    }

    private static Map<EntityId, Set<String>> roles(PostgresIdentityLookup lookup, List<String> groups) {
        try {
            return new EntityMembershipResolver(lookup, lookup, ROLES, new AdmissionSettings(false, true, PROVIDER,
                    AUDIENCE)).authorizedEntities(HUB, groups);
        } catch (IdentityAdmissionException refused) {
            return Map.of();
        }
    }

    private static Set<String> platformRoles(PostgresIdentityLookup lookup, List<String> groups) {
        try {
            return new PlatformGroupAuthorization(ROLES, lookup).platformRoles(KEY, groups);
        } catch (IdentityAdmissionException refused) {
            return Set.of();
        }
    }

    /** Rows as an earlier version stored them: names (no space), a GUID-shaped value, entity and platform-wide. */
    @Test
    void grantRowsFromBeforeGiveNothingWhateverTheirText() {
        Pg db = world();
        db.exec("insert into idn_group_grant (slot_id, product_code, issuer_uri, external_group, role) values "
                        + "('ENT-ALPHA-1', '" + PRODUCT + "', '" + HUB + "', 'Alpha-Admins', 'ADMIN'), "
                        + "('ENT-ALPHA-1', '" + PRODUCT + "', '" + HUB + "', 'finance', 'REVIEWER'), "
                        + "('ENT-ALPHA-2', '" + PRODUCT + "', '" + HUB + "', '" + OTHER_ID + "', 'REVIEWER')",
                "insert into idn_platform_grant (tenant_id, product_code, issuer_uri, external_group, role) values "
                        + "('" + ALPHA + "', '" + PRODUCT + "', '" + HUB + "', 'Ops-Staff', 'PLATFORM_OPS'), "
                        + "('" + ALPHA + "', '" + PRODUCT + "', '" + HUB + "', '" + OPS_ID + "', 'PLATFORM_OPS')");
        PostgresIdentityLookup lookup = new PostgresIdentityLookup(app(db), PRODUCT);

        assertEquals(Map.of(), roles(lookup, List.of("Alpha-Admins", "finance", OTHER_ID)),
                "an old grant row matched the token's exact text");
        assertEquals(Set.of(), platformRoles(lookup, List.of("Ops-Staff", OPS_ID)),
                "an old platform-wide row matched the token's exact text");
        PostgresGroupGrantStore store = new PostgresGroupGrantStore(app(db));
        assertEquals(Set.of(), store.grants("ENT-ALPHA-1", PRODUCT, HUB), "old rows listed as grants");
        assertEquals(Set.of(), store.platformGrants(ALPHA, PRODUCT, HUB), "old platform rows listed as grants");
    }

    /** IDs written through the store give their roles, exactly, in their own entity only; nothing else does. */
    @Test
    void idsWrittenThroughTheStoreGrantExactlyAndOnlyThere() {
        Pg db = world();
        PostgresGroupGrantStore store = new PostgresGroupGrantStore(app(db));
        store.add("ENT-ALPHA-1", PRODUCT, HUB, List.of(new Grant(ADMINS_ID, "ADMIN")));
        store.changePlatform(ALPHA, PRODUCT, HUB, List.of(new Grant(OPS_ID, "PLATFORM_OPS")), List.of(),
                GrantAuthor.app("tester"));
        PostgresIdentityLookup lookup = new PostgresIdentityLookup(app(db), PRODUCT);

        assertEquals(Map.of(EntityId.of(ALPHA_1), Set.of("ADMIN")), roles(lookup, List.of(ADMINS_ID)),
                "control: the ID grant");
        assertEquals(Set.of("PLATFORM_OPS"), platformRoles(lookup, List.of(OPS_ID)), "control: the platform ID");
        assertEquals(Set.of(new Grant(ADMINS_ID, "ADMIN")), store.grants("ENT-ALPHA-1", PRODUCT, HUB),
                "the store lists the ID as written");

        assertEquals(Map.of(), roles(lookup, List.of(ADMINS_ID.toUpperCase(), " " + ADMINS_ID, ADMINS_ID + " ",
                ADMINS_ID.substring(0, 8), "id:" + ADMINS_ID)), "a variant of the ID matched");
        assertEquals(Set.of(), platformRoles(lookup, List.of(OPS_ID.toUpperCase(), "id:" + OPS_ID, ADMINS_ID)),
                "a variant of the platform ID, or an entity ID, gave the platform role");
        assertEquals(Set.of(), platformRoles(lookup, List.of("Ops Staff", "ops-staff")),
                "a name gave the platform role");
    }

    /** The store refuses what is plainly a name, a path or a DN, and writes nothing. */
    @Test
    void theStoreRefusesNamesPathsAndDirectoryNames() {
        Pg db = world();
        PostgresGroupGrantStore store = new PostgresGroupGrantStore(app(db));
        for (String notAnId : List.of("Finance Readers", "/a/Finance", "a\\b", "CN=Admins,DC=example,DC=test",
                "tab\tname", "")) {
            assertThrows(IllegalArgumentException.class,
                    () -> store.add("ENT-ALPHA-1", PRODUCT, HUB, List.of(new Grant(notAnId, "ADMIN"))),
                    "entity grant accepted a value that is not an ID");
            assertThrows(IllegalArgumentException.class,
                    () -> store.changePlatform(ALPHA, PRODUCT, HUB, List.of(new Grant(notAnId, "PLATFORM_OPS")),
                            List.of(), GrantAuthor.app("tester")),
                    "platform grant accepted a value that is not an ID");
        }
        assertEquals(0L, db.count("select count(*) from idn_group_grant"), "a refused entity grant was written");
        assertEquals(0L, db.count("select count(*) from idn_platform_grant"), "a refused platform grant was written");
    }

    /**
     * Removing a group whose text starts like the stored form of another group (A, 03:24) removes only that group:
     * the other group's grant stays and still grants, and the history records exactly the one removal. A store may
     * instead refuse such a group outright; then nothing changes either.
     */
    @Test
    void removingAGroupThatLooksLikeAnotherGroupsStoredFormLeavesTheOtherGroup() {
        Pg db = world();
        PostgresGroupGrantStore store = new PostgresGroupGrantStore(app(db));
        String lookalike = "id:" + ADMINS_ID;
        store.add("ENT-ALPHA-1", PRODUCT, HUB, List.of(new Grant(ADMINS_ID, "ADMIN")));
        store.changePlatform(ALPHA, PRODUCT, HUB, List.of(new Grant(OPS_ID, "PLATFORM_OPS")), List.of(),
                GrantAuthor.app("tester"));
        boolean refused;
        try {
            store.add("ENT-ALPHA-1", PRODUCT, HUB, List.of(new Grant(lookalike, "ADMIN")));
            store.changePlatform(ALPHA, PRODUCT, HUB, List.of(new Grant("id:" + OPS_ID, "PLATFORM_OPS")), List.of(),
                    GrantAuthor.app("tester"));
            refused = false;
        } catch (IllegalArgumentException e) {
            refused = true;
        }
        long historyBefore = db.count("select count(*) from idn_grant_history");
        if (!refused) {
            store.remove("ENT-ALPHA-1", PRODUCT, HUB, List.of(new Grant(lookalike, "ADMIN")));
            store.changePlatform(ALPHA, PRODUCT, HUB, List.of(), List.of(new Grant("id:" + OPS_ID, "PLATFORM_OPS")),
                    GrantAuthor.app("tester"));
            assertEquals(historyBefore + 2, db.count("select count(*) from idn_grant_history"),
                    "the history does not record exactly the two removals");
        }
        assertEquals(Set.of(new Grant(ADMINS_ID, "ADMIN")), store.grants("ENT-ALPHA-1", PRODUCT, HUB),
                "removing the look-alike group took the other group's entity grant");
        assertEquals(Set.of(new Grant(OPS_ID, "PLATFORM_OPS")), store.platformGrants(ALPHA, PRODUCT, HUB),
                "removing the look-alike group took the other group's platform grant");
        PostgresIdentityLookup lookup = new PostgresIdentityLookup(app(db), PRODUCT);
        assertEquals(Map.of(EntityId.of(ALPHA_1), Set.of("ADMIN")), roles(lookup, List.of(ADMINS_ID)),
                "the other group no longer grants");
        assertEquals(Set.of("PLATFORM_OPS"), platformRoles(lookup, List.of(OPS_ID)),
                "the other group's platform role is gone");
    }
}
