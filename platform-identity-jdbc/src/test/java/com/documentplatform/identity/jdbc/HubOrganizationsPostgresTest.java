package com.documentplatform.identity.jdbc;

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

import javax.sql.DataSource;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Identity V7: the hub registry ({@code idn_hub_organization}), read only by the app's user. */
class HubOrganizationsPostgresTest {

    static final URI HUB = URI.create("https://hub.example.test/realms/hub");
    static final String AUD = "api://product-a";
    static final ConnectionKey KEY = new ConnectionKey("hub", HUB, AUD);
    static final String C1 = "TEN-TEST-C1";
    static final String C2 = "TEN-TEST-C2";
    static final String OPS = "TEN-TEST-OPS";
    static final String DML = "select, insert, update, delete";

    static final EntityRoleCatalog ROLES = new EntityRoleCatalog() {
        @Override
        public Optional<String> canonicalEntityRole(String name) {
            return List.of("READER", "PLATFORM_OPS").stream().filter(r -> r.equalsIgnoreCase(name)).findFirst();
        }

        @Override
        public boolean isPlatformRole(String role) {
            return role.equals("PLATFORM_OPS");
        }
    };

    private static void customer(DataSource app, String tenant, String... slots) {
        PostgresEntityStore entities = new PostgresEntityStore(app);
        entities.saveCustomer(tenant, "Customer " + tenant);
        entities.syncSlots(tenant, List.of(slots));
        for (String s : slots) assertFalse(entities.activate(s, "Name " + s, "admin-1", Instant.now()).refused());
        new PostgresLoginConnectionStore(app).insert(new LoginConnection(UUID.randomUUID(), tenant, "PRODUCT_A", "hub",
                IdentityProviderType.OIDC, HUB, null, AUD, null, IdentityConnectionStatus.ACTIVE, 1),
                ChangeSource.SETUP, "setup");
    }

    /** The schema step's owner writes the registry, as set-up will. */
    private static void organization(Pg db, String alias, String tenant, String kind) {
        db.exec("insert into idn_hub_organization (product_code, issuer_uri, organization_alias, tenant_id, kind) "
                + "values ('PRODUCT_A', '" + HUB + "', '" + alias + "', '" + tenant + "', '" + kind + "')");
    }

    record Installed(Pg db, DataSource app) {
    }

    private static Installed installed() {
        Pg db = Pg.migrated();
        DataSource app = db.appUser(DML);
        customer(app, C1, "ENT-TEST-C1");
        customer(app, C2, "ENT-TEST-C2A", "ENT-TEST-C2B");
        customer(app, OPS);
        organization(db, "c1", C1, "CUSTOMER");
        organization(db, "c2", C2, "CUSTOMER");
        organization(db, "ops", OPS, "STAFF");
        PostgresGroupGrantStore grants = new PostgresGroupGrantStore(app);
        grants.add("ENT-TEST-C1", "PRODUCT_A", HUB, Set.of(new Grant("Supervisors", "READER")));
        grants.add("ENT-TEST-C2A", "PRODUCT_A", HUB, Set.of(new Grant("Supervisors", "READER")));
        grants.changePlatform(OPS, "PRODUCT_A", HUB, List.of(new Grant("Platform-Operators", "PLATFORM_OPS")),
                List.of(), GrantAuthor.setup("setup", "run-1"));
        return new Installed(db, app);
    }

    private static EntityId entity(String slot) {
        return EntityId.of(EntityUuid.fromSlotId(slot));
    }

    @Test
    void theAppReadsTheRegistryAndTheCustomersEntities() {
        Installed w = installed();
        Pg db = w.db();
        DataSource app = w.app();
        PostgresHubOrganizations orgs = new PostgresHubOrganizations(app, "PRODUCT_A");
        assertEquals(Optional.of(new HubOrganization("c2", C2, HubOrganization.Kind.CUSTOMER)), orgs.find(KEY, "c2"));
        assertEquals(Optional.of(new HubOrganization("ops", OPS, HubOrganization.Kind.STAFF)), orgs.find(KEY, "ops"));
        assertEquals(Optional.empty(), orgs.find(KEY, "C2"), "matched exactly");
        assertEquals(Optional.empty(), orgs.find(new ConnectionKey("hub", URI.create("https://other.example.test"), AUD),
                "c2"));
        assertEquals(Optional.empty(), new PostgresHubOrganizations(app, "PRODUCT_B").find(KEY, "c2"));

        PostgresCustomerEntities entities = new PostgresCustomerEntities(app);
        assertEquals(Set.of(entity("ENT-TEST-C2A"), entity("ENT-TEST-C2B")), entities.entitiesOf(C2));
        assertEquals(Set.of(), entities.entitiesOf("TEN-TEST-NONE"));

        PostgresIdentityLookup lookup = new PostgresIdentityLookup(app, "PRODUCT_A");
        assertEquals(Map.of("Platform-Operators", Set.of("PLATFORM_OPS")), lookup.activePlatformGrants(KEY, OPS));
        assertEquals(Map.of(), lookup.activePlatformGrants(KEY, C1));
    }

    @Test
    void customerFirstAdmissionOnPostgresClosesBothFindings() {
        Installed w = installed();
        Pg db = w.db();
        DataSource app = w.app();
        PostgresIdentityLookup lookup = new PostgresIdentityLookup(app, "PRODUCT_A");
        var admission = new CustomerFirstAdmission(lookup, lookup, lookup, new PostgresHubOrganizations(app, "PRODUCT_A"),
                new PostgresCustomerEntities(app), ROLES, new AdmissionSettings(true, true, "hub", AUD));
        assertEquals(Set.of(entity("ENT-TEST-C1")),
                admission.authorizedEntities(HUB, List.of("Supervisors"), List.of("c1")).keySet());
        assertEquals(Set.of(entity("ENT-TEST-C2A")),
                admission.authorizedEntities(HUB, List.of("Supervisors"), List.of("c2")).keySet());
        assertEquals(Set.of(), admission.platformRoles(HUB, List.of("Platform-Operators"), List.of("c1")));
        assertEquals(Set.of("PLATFORM_OPS"), admission.platformRoles(HUB, List.of("Platform-Operators"), List.of("ops")));
    }

    @Test
    void theTableKeepsItsRules() {
        Pg db = installed().db();
        assertThrows(IllegalStateException.class, () -> organization(db, "c1", C2, "CUSTOMER"), "one row per alias");
        assertThrows(IllegalStateException.class, () -> organization(db, "ops2", C1, "STAFF"), "one staff organization");
        assertThrows(IllegalStateException.class, () -> organization(db, "c9", "TEN-TEST-NONE", "CUSTOMER"),
                "the customer must exist");
        assertThrows(IllegalStateException.class, () -> organization(db, "c9", C1, "OTHER"));
        assertThrows(IllegalStateException.class, () -> organization(db, "", C1, "CUSTOMER"));
    }

    @Test
    void theAppsUserNeedsOnlySelectOnTheRegistry() {
        Installed w = installed();
        Pg db = w.db();
        DataSource app = w.app();
        db.exec("revoke insert, update, delete on idn_hub_organization from " + db.schema + "_app");
        assertDoesNotThrow(() -> IdentitySchema.verify(app));
        assertTrue(new PostgresHubOrganizations(app, "PRODUCT_A").find(KEY, "c1").isPresent());
    }

    @Test
    void aRegistryThatCannotBeReadIsNull() {
        Installed w = installed();
        Pg db = w.db();
        DataSource app = w.app();
        db.exec("revoke select on idn_hub_organization from " + db.schema + "_app");
        assertNull(new PostgresHubOrganizations(app, "PRODUCT_A").find(KEY, "c1"));
        db.exec("revoke select on idn_entity from " + db.schema + "_app");
        assertNull(new PostgresCustomerEntities(app).entitiesOf(C1));
    }
}
