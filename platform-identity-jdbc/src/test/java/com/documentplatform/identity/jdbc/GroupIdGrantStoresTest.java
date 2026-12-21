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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A grant's group is the login system's permanent group ID. The stores refuse to write a value that is plainly a group
 * name, and a name row from before (written straight into the table) grants nothing. In memory and in Postgres as the
 * DML-only app user. Made-up customer, groups and IDs.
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
    void nameRowsFromBeforeGrantNothingAndCanStillBeRemoved() {
        SharedLoginKeyTest.World w = oneCustomer("postgres");
        w.grants().add(ONE_SLOT, "PRODUCT_A", ISSUER, List.of(new Grant(UNDERWRITERS_ID, "READER")));
        // Rows as setup wrote them before group IDs were required, straight into the tables.
        w.db().exec("insert into idn_group_grant (slot_id, product_code, issuer_uri, external_group, role) values ('"
                + ONE_SLOT + "', 'PRODUCT_A', '" + ISSUER + "', 'Underwriters Team', 'READER')");
        w.db().exec("insert into idn_platform_grant (tenant_id, product_code, issuer_uri, external_group, role) "
                + "values ('" + ONE + "', 'PRODUCT_A', '" + ISSUER + "', 'Platform Staff', 'PLATFORM_OPS')");

        EntityId one = EntityId.of(EntityUuid.fromSlotId(ONE_SLOT));
        assertEquals(Map.of(), w.resolver().authorizedEntities(ISSUER, List.of("Underwriters Team")),
                "a stored name never matches, even the same name");
        assertEquals(Set.of(), w.platformAuthorization().platformRoles(KEY, List.of("Platform Staff")));
        assertEquals(Map.of(one, Set.of("READER")),
                w.resolver().authorizedEntities(ISSUER, List.of(UNDERWRITERS_ID, "Underwriters Team")));

        assertEquals(1, w.grants().remove(ONE_SLOT, "PRODUCT_A", ISSUER,
                List.of(new Grant("Underwriters Team", "READER"))), "an old name row can still be removed");
        assertEquals(1, w.platform().changePlatform(ONE, "PRODUCT_A", ISSUER, List.of(),
                List.of(new Grant("Platform Staff", "PLATFORM_OPS")), GrantAuthor.setup("setup", "run-2")));
        assertFalse(w.grants().grants(ONE_SLOT, "PRODUCT_A", ISSUER).contains(new Grant("Underwriters Team",
                "READER")));
    }
}
