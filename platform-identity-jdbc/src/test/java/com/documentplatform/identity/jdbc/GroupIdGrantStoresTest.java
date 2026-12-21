package com.documentplatform.identity.jdbc;

import com.documentplatform.identity.EntityUuid;
import com.documentplatform.identity.admission.EntityId;
import com.documentplatform.identity.mapping.Grant;
import com.documentplatform.identity.store.GrantAuthor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.documentplatform.identity.jdbc.PostgresIdentityStoresTest.ISSUER;
import static com.documentplatform.identity.jdbc.SharedLoginKeyTest.AUD;
import static com.documentplatform.identity.jdbc.SharedLoginKeyTest.KEY;
import static com.documentplatform.identity.jdbc.SharedLoginKeyTest.ONE;
import static com.documentplatform.identity.jdbc.SharedLoginKeyTest.ONE_SLOT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A grant's group is the login system's permanent group ID. The stores refuse to write a value that is plainly a group
 * name, and every row written before group IDs were required grants nothing, whatever its text. In memory and in
 * Postgres as the DML-only app user. Made-up customer, groups and IDs.
 */
class GroupIdGrantStoresTest {

    private static final String UNDERWRITERS_ID = "3c0f5a52-9b1d-4e7a-8f6c-2d4b1a0e9c37";
    private static final String STAFF_ID = "a7e2d9c4-1b3f-4a6e-9d8c-5f0b2e1a7c94";

    private static SharedLoginKeyTest.World oneCustomer(String kind) {
        SharedLoginKeyTest.World w = SharedLoginKeyTest.world(kind);
        w.customer(ONE, ONE_SLOT, "One");
        w.active(ONE, AUD);
        return w;
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void idGrantsGiveTheirRolesAndANewGroupWithTheOldNameGetsNothing(String kind) {
        SharedLoginKeyTest.World w = oneCustomer(kind);
        w.grants().add(ONE_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant(UNDERWRITERS_ID, "READER")));
        w.platform().changePlatform(ONE, "PRODUCT_A", ISSUER, List.of(new Grant(STAFF_ID, "PLATFORM_OPS")),
                List.of(), GrantAuthor.setup("setup", "run-1"));

        EntityId one = EntityId.of(EntityUuid.fromSlotId(ONE_SLOT));
        assertEquals(Map.of(one, Set.of("READER")), w.resolver().authorizedEntities(ISSUER, List.of(UNDERWRITERS_ID)));
        assertEquals(Set.of("PLATFORM_OPS"), w.platformAuthorization().platformRoles(KEY, List.of(STAFF_ID)));

        // A group created, renamed or recreated with a granted group's name has another ID, or sends a name.
        assertEquals(Map.of(), w.resolver().authorizedEntities(ISSUER,
                List.of("Underwriters", "0e1d2c3b-4a59-4876-8a9b-0c1d2e3f4a5b", UNDERWRITERS_ID.toUpperCase())));
        assertEquals(Set.of(), w.platformAuthorization().platformRoles(KEY,
                List.of("Platform Staff", STAFF_ID.toUpperCase(), STAFF_ID.substring(1))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void theStoresRefuseToWriteAPlainNameAndWriteNothing(String kind) {
        SharedLoginKeyTest.World w = oneCustomer(kind);
        for (String name : List.of("Underwriters Team", "/corp/underwriters", "CORP\\underwriters",
                "CN=Underwriters,OU=Groups")) {
            assertThrows(IllegalArgumentException.class, () -> w.grants().add(ONE_SLOT, "PRODUCT_A", ISSUER,
                    List.of(new Grant(UNDERWRITERS_ID, "READER"), new Grant(name, "READER"))));
            assertThrows(IllegalArgumentException.class, () -> w.platform().changePlatform(ONE, "PRODUCT_A", ISSUER,
                    List.of(new Grant(name, "PLATFORM_OPS")), List.of(), GrantAuthor.setup("setup", "run-1")));
        }
        assertEquals(Set.of(), w.grants().grants(ONE_SLOT, "PRODUCT_A", ISSUER), "nothing half written");
        assertEquals(Set.of(), w.platform().platformGrants(ONE, "PRODUCT_A", ISSUER));
    }

    @Test
    void everyRowFromBeforeGrantsNothingWhateverItsTextAndCanStillBeRemoved() {
        SharedLoginKeyTest.World w = oneCustomer("postgres");
        w.grants().add(ONE_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant(UNDERWRITERS_ID, "READER")));
        // Rows as written before group IDs were required, straight into the tables: names with and without spaces,
        // and one whose text happens to look like an ID.
        for (String old : List.of("Underwriters Team", "Alpha-Admins", STAFF_ID)) {
            w.db().exec("insert into idn_group_grant (slot_id, product_code, issuer_uri, external_group, role) values ('"
                    + ONE_SLOT + "', 'PRODUCT_A', '" + ISSUER + "', '" + old + "', 'EDITOR')");
            w.db().exec("insert into idn_platform_grant (tenant_id, product_code, issuer_uri, external_group, role) "
                    + "values ('" + ONE + "', 'PRODUCT_A', '" + ISSUER + "', '" + old + "', 'PLATFORM_OPS')");
        }

        EntityId one = EntityId.of(EntityUuid.fromSlotId(ONE_SLOT));
        List<String> sent = List.of("Underwriters Team", "Alpha-Admins", STAFF_ID);
        assertEquals(Map.of(), w.resolver().authorizedEntities(ISSUER, sent),
                "a row from before never matches, even the same text");
        assertEquals(Set.of(), w.platformAuthorization().platformRoles(KEY, sent));
        assertEquals(Map.of(one, Set.of("READER")),
                w.resolver().authorizedEntities(ISSUER, List.of(UNDERWRITERS_ID, "Alpha-Admins")));
        assertEquals(Set.of(new Grant(UNDERWRITERS_ID, "READER")), w.grants().grants(ONE_SLOT, "PRODUCT_A", ISSUER),
                "rows from before are not listed as grants");
        assertEquals(Set.of(), w.platform().platformGrants(ONE, "PRODUCT_A", ISSUER));

        // Granted again through the store, the ID grants.
        w.platform().changePlatform(ONE, "PRODUCT_A", ISSUER, List.of(new Grant(STAFF_ID, "PLATFORM_OPS")),
                List.of(), GrantAuthor.setup("setup", "run-2"));
        assertEquals(Set.of("PLATFORM_OPS"), w.platformAuthorization().platformRoles(KEY, List.of(STAFF_ID)));

        assertEquals(1, w.grants().remove(ONE_SLOT, "PRODUCT_A", ISSUER,
                List.of(new Grant("Underwriters Team", "EDITOR"))), "a row from before can still be removed");
        assertEquals(1, w.platform().changePlatform(ONE, "PRODUCT_A", ISSUER, List.of(),
                List.of(new Grant("Alpha-Admins", "PLATFORM_OPS")), GrantAuthor.setup("setup", "run-3")));
        assertEquals(3, w.db().count("select count(*) from idn_group_grant"), "the others kept");
        assertEquals(3, w.db().count("select count(*) from idn_platform_grant"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "postgres"})
    void removingAGroupWhoseIdStartsWithTheMarkLeavesTheOtherGroupAlone(String kind) {
        SharedLoginKeyTest.World w = oneCustomer(kind);
        String marked = "id:" + UNDERWRITERS_ID; // another group's ID, equal to the stored form of UNDERWRITERS_ID
        w.grants().add(ONE_SLOT, "PRODUCT_A", ISSUER,
                List.of(new Grant(UNDERWRITERS_ID, "READER"), new Grant(marked, "READER")));
        w.platform().changePlatform(ONE, "PRODUCT_A", ISSUER, List.of(new Grant(STAFF_ID, "PLATFORM_OPS"),
                new Grant("id:" + STAFF_ID, "PLATFORM_OPS")), List.of(), GrantAuthor.setup("setup", "run-1"));

        assertEquals(1, w.grants().remove(ONE_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant(marked, "READER"))));
        assertEquals(1, w.platform().changePlatform(ONE, "PRODUCT_A", ISSUER, List.of(),
                List.of(new Grant("id:" + STAFF_ID, "PLATFORM_OPS")), GrantAuthor.setup("setup", "run-2")));

        EntityId one = EntityId.of(EntityUuid.fromSlotId(ONE_SLOT));
        assertEquals(Map.of(one, Set.of("READER")), w.resolver().authorizedEntities(ISSUER, List.of(UNDERWRITERS_ID)));
        assertEquals(Map.of(), w.resolver().authorizedEntities(ISSUER, List.of(marked)));
        assertEquals(Set.of(new Grant(UNDERWRITERS_ID, "READER")), w.grants().grants(ONE_SLOT, "PRODUCT_A", ISSUER));
        assertEquals(Set.of("PLATFORM_OPS"), w.platformAuthorization().platformRoles(KEY, List.of(STAFF_ID)));
        assertEquals(Set.of(new Grant(STAFF_ID, "PLATFORM_OPS")),
                w.platform().platformGrants(ONE, "PRODUCT_A", ISSUER));
        if (w.db() != null) {
            assertEquals(1, w.db().count("select count(*) from idn_grant_history where change = 'REMOVED' and scope = "
                    + "'ENTITY'"), "one history row, for the group removed");
            assertEquals(1, w.db().count("select count(*) from idn_grant_history where change = 'REMOVED' and scope = "
                    + "'PLATFORM'"));
        }
    }
}
