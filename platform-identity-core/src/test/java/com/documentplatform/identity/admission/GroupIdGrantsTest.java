package com.documentplatform.identity.admission;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A grant's group is the login system's permanent group ID. A claim value matches only that exact ID; a value that is
 * plainly a group name or a path never matches, even when a grant holds exactly that text. All values are made up.
 */
class GroupIdGrantsTest {

    private static final EntityId A = EntityId.of(UUID.fromString("00000000-0000-0000-0000-00000000000a"));
    private static final EntityId B = EntityId.of(UUID.fromString("00000000-0000-0000-0000-00000000000b"));
    private static final String READERS_ID = "6f1c2e7a-0d3b-4c55-9a1e-2b7d8c9e0f11";
    private static final String OTHER_ID = "0b9a8c7d-6e5f-4a3b-8c2d-1e0f9a8b7c6d";
    private static final String OPS_ID = "d4c3b2a1-2222-4333-8444-5555aaaabbbb";
    private static final ConnectionKey KEY = new ConnectionKey("corp-login",
            URI.create("https://login.example.test/tenant-1"), "api://product-a");

    private final EntityGroupAuthorization entity = new EntityGroupAuthorization(new TestRoleCatalog());

    @Test void anIdGrantMatchesThatIdExactly() {
        var grants = Map.of(A, Map.of(READERS_ID, Set.of("DOCUMENT_PROCESSOR")));
        assertTrue(entity.hasMatchingGroup(List.of(READERS_ID), grants.get(A)));
        assertEquals(Set.of("DOCUMENT_PROCESSOR"), entity.authorizedRoles(A, List.of(READERS_ID), grants));
    }

    @Test void aGroupMadeOrRenamedToAGrantedNameHasAnotherIdAndGetsNoRole() {
        // The grant holds the group's ID. A new group, a renamed one or one recreated with the old name has another
        // ID; if the login system sent the name instead, the name is no match either.
        var grants = Map.of(A, Map.of(READERS_ID, Set.of("DOCUMENT_PROCESSOR")));
        assertFalse(entity.hasMatchingGroup(List.of(OTHER_ID, "Finance Readers", "Finance-Readers"), grants.get(A)));
        assertThrows(IdentityAdmissionException.class,
                () -> entity.authorizedRoles(A, List.of(OTHER_ID, "Finance Readers"), grants));
    }

    @Test void aGroupRenamedAwayKeepsItsRoleBecauseItsIdStaysTheSame() {
        var grants = Map.of(A, Map.of(READERS_ID, Set.of("DOCUMENT_PROCESSOR")));
        assertEquals(Set.of("DOCUMENT_PROCESSOR"), entity.authorizedRoles(A, List.of(READERS_ID), grants));
    }

    @Test void aStoredNameNeverMatchesEvenTheSameTextFromTheToken() {
        // Grants written before permanent IDs, holding display names or paths: fail closed.
        for (String name : List.of("Finance Readers", "/a/Finance", "a\\Finance", "CN=Finance,OU=Groups", "Finance\t")) {
            var grants = Map.of(A, Map.of(name, Set.of("DOCUMENT_PROCESSOR")));
            assertFalse(entity.hasMatchingGroup(List.of(name), grants.get(A)), "a name never matches");
            assertThrows(IdentityAdmissionException.class, () -> entity.authorizedRoles(A, List.of(name), grants));
        }
    }

    @Test void theLastPartOfAPathIsNoMatchForAnIdGrant() {
        var grants = Map.of(A, Map.of(READERS_ID, Set.of("DOCUMENT_PROCESSOR")));
        assertFalse(entity.hasMatchingGroup(List.of("Finance", "/a/Finance", "/b/Finance"), grants.get(A)));
    }

    @Test void aGroupOfOneEntityGetsNothingInAnotherEntityOfTheSameCustomer() {
        var grants = Map.of(A, Map.of(READERS_ID, Set.of("DOCUMENT_PROCESSOR")),
                B, Map.of(OTHER_ID, Set.of("TENANT_IT_ADMIN")));
        assertEquals(Set.of("DOCUMENT_PROCESSOR"), entity.authorizedRoles(A, List.of(READERS_ID), grants));
        assertThrows(IdentityAdmissionException.class, () -> entity.authorizedRoles(B, List.of(READERS_ID), grants));
    }

    @Test void caseAndSpaceVariantsOfAnIdAreNoMatch() {
        var grants = Map.of(A, Map.of(READERS_ID, Set.of("DOCUMENT_PROCESSOR")));
        assertFalse(entity.hasMatchingGroup(
                List.of(READERS_ID.toUpperCase(), " " + READERS_ID, READERS_ID + " ", READERS_ID.substring(1)),
                grants.get(A)));
    }

    @Test void platformRolesComeOnlyFromAnExactIdNeverFromAName() {
        var catalog = new TestRoleCatalog();
        PlatformGroupGrants ids = key -> Map.of(OPS_ID, Set.of("PLATFORM_OPERATIONS_ADMIN"));
        PlatformGroupGrants names = key -> Map.of("Platform Operations", Set.of("PLATFORM_OPERATIONS_ADMIN"));
        assertEquals(Set.of("PLATFORM_OPERATIONS_ADMIN"),
                new PlatformGroupAuthorization(catalog, ids).platformRoles(KEY, List.of(OPS_ID)));
        assertEquals(Set.of(), new PlatformGroupAuthorization(catalog, ids)
                .platformRoles(KEY, List.of("Platform Operations", OPS_ID.toUpperCase(), OTHER_ID)));
        assertEquals(Set.of(), new PlatformGroupAuthorization(catalog, names)
                .platformRoles(KEY, List.of("Platform Operations")));
    }

    @Test void theRuleRefusesPlainNamesAndPathsAndNeverRepeatsTheValue() {
        for (String id : List.of(READERS_ID, "S-1-5-21-1004336348-1177238915-682003330-512", "00g1abcdEFGH2345ijkl",
                "kZ3s9vQe0UarCT3hXq1dbA==", "finance-readers")) {
            assertTrue(GroupId.isAllowed(id), "not refused (which never means trusted)");
        }
        for (String name : List.of("", "Finance Readers", "/team/finance", "CORP\\finance", "CN=Finance,OU=Groups",
                "finance\u00a0readers", "line\nbreak", "x".repeat(GroupId.MAX_LENGTH + 1))) {
            assertFalse(GroupId.isAllowed(name));
            String reason = GroupId.problem(name).orElseThrow();
            assertFalse(!name.isEmpty() && name.length() < 100 && reason.contains(name), "the reason never repeats it");
            assertThrows(IllegalArgumentException.class, () -> GroupId.require(name));
        }
        assertFalse(GroupId.isAllowed(null));
        assertEquals(READERS_ID, GroupId.require(READERS_ID));
    }
}
