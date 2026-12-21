package com.documentplatform.identity.hubpoc;

import com.documentplatform.identity.AuthenticatedIdentity;
import com.documentplatform.identity.IdentityClaimConfig;
import com.documentplatform.identity.IdentityConnectionStatus;
import com.documentplatform.identity.IdentityProviderType;
import com.documentplatform.identity.admission.AdmissionSettings;
import com.documentplatform.identity.admission.ConnectionKey;
import com.documentplatform.identity.admission.EntityId;
import com.documentplatform.identity.admission.EntityMembershipResolver;
import com.documentplatform.identity.admission.EntityRoleCatalog;
import com.documentplatform.identity.admission.IdentityAdmissionException;
import com.documentplatform.identity.admission.PlatformGroupAuthorization;
import com.documentplatform.identity.inmemory.InMemoryIdentityStore;
import com.documentplatform.identity.mapping.Grant;
import com.documentplatform.identity.push.PushCaller;
import com.documentplatform.identity.push.PushCallerInput;
import com.documentplatform.identity.push.PushCallerResult;
import com.documentplatform.identity.push.PushCallerSettings;
import com.documentplatform.identity.push.PushRefusal;
import com.documentplatform.identity.spring.OidcJwtIdentityNormalizer;
import com.documentplatform.identity.spring.RequiredAudienceValidator;
import com.documentplatform.identity.store.ChangeSource;
import com.documentplatform.identity.store.GrantAuthor;
import com.documentplatform.identity.store.LoginConnection;
import com.documentplatform.identity.store.MachineBinding;
import com.documentplatform.identity.hubpoc.HubBrowser.Person;
import com.documentplatform.identity.hubpoc.HubBrowser.SignIn;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hub proof of concept (sign-in design note, step 1): three made-up customers behind one login hub, and the eight
 * checks of the agreed login design. Every token goes through platform-core's real check and admission.
 *
 * <p>Customer 1 signs in through its own OIDC login system (one entity), customer 2 through its SAML one (entities A
 * and B), customer 3 with accounts held in the hub (one entity). Our staff are an Organization of their own with a
 * one-time code. All of them reach the app through the hub's one issuer, so they share one connection key.
 *
 * <p>Runs only when asked for: {@code -Dplatform.hubpoc=true} (one throwaway Keycloak test container, about 30 s).
 */
@EnabledIfSystemProperty(named = "platform.hubpoc", matches = "true")
class HubProofOfConceptTest {

    static final String PRODUCT = "POC_PRODUCT";
    static final String PROVIDER = "poc-hub";
    static final String AUDIENCE = "api://poc-product";
    static final String C1 = "TEN-POC-C1", C2 = "TEN-POC-C2", C3 = "TEN-POC-C3", OPS = "TEN-POC-OPS";
    static final String C1_ONLY = "ENT-POC-C1-1", C2_A = "ENT-POC-C2-A", C2_B = "ENT-POC-C2-B", C3_ONLY = "ENT-POC-C3-1";

    static final Person ALICE = new Person("alice@c1.example", "alice", "poc-pass-alice", null);  // c1, Supervisors
    static final Person DAVE = new Person("dave@c2.example", "dave", "poc-pass-dave", null);      // c2, Supervisors
    static final Person ERIN = new Person("erin@c2.example", "erin", "poc-pass-erin", null);      // c2, entity A only
    static final Person GINA = new Person("gina@c2.example", "gina", "poc-pass-gina", null);      // c2, A and B
    static final Person CAROL = Person.of("carol@c3.example", "poc-pass-carol");                  // c3, hub account
    static final Person CARL = Person.of("carl@c3.example", "poc-pass-carl");                     // c3, "Platform-Operators"
    static final Person SAM = new Person("sam@ops.example", "sam@ops.example", "poc-pass-sam",
            "poc-staff-totp-key-0001");                                                           // our staff

    /** The registry the product owns: hub Organization → customer (the prototype of design note item 4). */
    static final Map<String, String> ORGANIZATIONS = Map.of("c1", C1, "c2", C2, "c3", C3, "ops", OPS);

    static HubKeycloak hub;
    static NimbusJwtDecoder decoder;
    static InMemoryIdentityStore store;
    static EntityMembershipResolver memberships;
    static PlatformGroupAuthorization platform;
    static ConnectionKey key;
    static final Map<String, Object> SHAPES = new TreeMap<>();

    static final EntityRoleCatalog ROLES = new EntityRoleCatalog() {
        @Override
        public Optional<String> canonicalEntityRole(String name) {
            return Set.of("SUPERVISOR", "STAFF", "REVIEWER", "PLATFORM_OPERATOR").contains(name)
                    ? Optional.of(name) : Optional.empty();
        }

        @Override
        public boolean isPlatformRole(String role) {
            return role.equals("PLATFORM_OPERATOR");
        }
    };

    @BeforeAll
    static void startTheHub() {
        hub = new HubKeycloak().start();
        URI issuer = URI.create(hub.issuer());
        decoder = NimbusJwtDecoder.withJwkSetUri(hub.issuer() + "/protocol/openid-connect/certs").build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(
                hub.issuer()), new RequiredAudienceValidator(AUDIENCE)));
        key = new ConnectionKey(PROVIDER, issuer, AUDIENCE);

        store = new InMemoryIdentityStore();
        customer(C1, issuer, List.of(C1_ONLY));
        customer(C2, issuer, List.of(C2_A, C2_B));
        customer(C3, issuer, List.of(C3_ONLY));
        customer(OPS, issuer, List.of());
        // The same group name in two customers: the case the login design warns about.
        store.add(C1_ONLY, PRODUCT, issuer, List.of(new Grant("Supervisors", "SUPERVISOR")));
        store.add(C2_A, PRODUCT, issuer, List.of(new Grant("Supervisors", "SUPERVISOR"),
                new Grant("Entity-A-Staff", "STAFF")));
        store.add(C2_B, PRODUCT, issuer, List.of(new Grant("Entity-B-Staff", "STAFF")));
        store.add(C3_ONLY, PRODUCT, issuer, List.of(new Grant("Reviewers", "REVIEWER")));
        store.changePlatform(OPS, PRODUCT, issuer, List.of(new Grant("Platform-Operators", "PLATFORM_OPERATOR")),
                List.of(), GrantAuthor.app(GrantAuthor.UNNAMED_APP_USER));
        // One service account per entity of customer 2.
        store.insertBinding(MachineBinding.create(C2, PRODUCT, "c2-a-sender", C2_A, "sender-a", null),
                ChangeSource.SETUP, "setup");
        store.insertBinding(MachineBinding.create(C2, PRODUCT, "c2-b-sender", C2_B, "sender-b", null),
                ChangeSource.SETUP, "setup");

        memberships = new EntityMembershipResolver(store.lookup(PRODUCT), store.lookup(PRODUCT), ROLES,
                new AdmissionSettings(true, true, PROVIDER, AUDIENCE));
        platform = new PlatformGroupAuthorization(ROLES, store.lookup(PRODUCT));
    }

    private static void customer(String tenant, URI issuer, List<String> slots) {
        store.saveCustomer(tenant, "Customer " + tenant);
        store.syncSlots(tenant, slots);
        for (String slot : slots) store.activate(slot, "Entity " + slot, "setup", Instant.parse("2026-12-20T10:00:00Z"));
        store.insert(new LoginConnection(UUID.randomUUID(), tenant, PRODUCT, PROVIDER, IdentityProviderType.OIDC,
                issuer, "poc-web", AUDIENCE, null, IdentityConnectionStatus.ACTIVE, 1), ChangeSource.SETUP, "setup");
    }

    @AfterAll
    static void report() {
        if (hub != null) hub.close();
        System.out.println("HUB-POC claim shapes " + SHAPES);
    }

    // ---- the checks --------------------------------------------------------------------------------------------

    /** Check 1: each customer's people land only in their own customer's entities. */
    @Test
    void check1EachCustomersPeopleLandOnlyInTheirOwnEntities() {
        assertEquals(Set.of(slot(C1_ONLY)), admittedWithinOrganization(ALICE).keySet());
        assertEquals(Set.of(slot(C2_A)), admittedWithinOrganization(ERIN).keySet());
        assertEquals(Set.of(slot(C2_A), slot(C2_B)), admittedWithinOrganization(GINA).keySet());
        assertEquals(Set.of(slot(C3_ONLY)), admittedWithinOrganization(CAROL).keySet());
        assertEquals(Set.of(), admittedWithinOrganization(SAM).keySet(), "staff are in no customer's entity");
    }

    /**
     * Check 2: a customer 1 person is refused in customer 2 when both have a group of the same name. Today's
     * admission takes the group name alone (one issuer, one connection key for every customer), so it lets the
     * person into both: the expected finding. With the Organization from the token mapped to the customer, it holds.
     */
    @Test
    void check2SameNamedGroupsInTwoCustomers() {
        Jwt alice = token(ALICE);
        Map<EntityId, Set<String>> today = memberships.authorizedEntities(URI.create(hub.issuer()), groups(alice));
        assertEquals(Set.of(slot(C1_ONLY), slot(C2_A)), today.keySet(),
                "FINDING: on today's admission a customer 1 supervisor is also admitted to customer 2's entity A");
        assertEquals(Set.of(slot(C1_ONLY)), withinOrganization(alice, today).keySet());
        assertEquals(Set.of(slot(C2_A)), admittedWithinOrganization(DAVE).keySet(), "and the other way round");
    }

    /** Check 3: in customer 2, a person assigned to entity A cannot open entity B. */
    @Test
    void check3OneEntityCannotOpenTheOther() {
        Map<EntityId, Set<String>> erin = admittedWithinOrganization(ERIN);
        assertEquals(slot(C2_A), memberships.select(slot(C2_A), erin));
        assertThrows(IdentityAdmissionException.class, () -> memberships.select(slot(C2_B), erin));
    }

    /** Check 4: a person assigned to both entities chooses one and can switch (the choice is checked each time). */
    @Test
    void check4ChooseAndSwitch() {
        Map<EntityId, Set<String>> gina = admittedWithinOrganization(GINA);
        assertThrows(IdentityAdmissionException.class, () -> memberships.selectOnlyIfUnambiguous(gina),
                "two entities: the person must choose");
        assertEquals(slot(C2_A), memberships.select(slot(C2_A), gina));
        assertEquals(slot(C2_B), memberships.select(slot(C2_B), gina), "the same sign-in switches to B");
        assertEquals(Set.of("STAFF"), gina.get(slot(C2_A)));
    }

    /**
     * Check 5 is the app's (each entity's own redaction rules). platform-core's part: the two entities are told apart
     * in every admission, so the app always knows which entity's rules apply.
     */
    @Test
    void check5TheTwoEntitiesAreToldApart() {
        Map<EntityId, Set<String>> gina = admittedWithinOrganization(GINA);
        assertNotEquals(slot(C2_A), slot(C2_B));
        assertEquals(2, gina.size());
        assertEquals(C2, store.entity(slot(C2_A).value()).orElseThrow().tenantId());
        assertEquals(C2, store.entity(slot(C2_B).value()).orElseThrow().tenantId());
    }

    /** Check 6: a service account for one entity cannot push into another; a person's token is no service account. */
    @Test
    void check6AServiceAccountPushesOnlyForItsOwnEntity() {
        PushCaller push = new PushCaller(store.pushCallerDirectory(), PushCallerSettings.of(PRODUCT));
        Jwt a = decoder.decode(hub.serviceToken("c2-a-sender", "poc-sender-secret-a"));
        Jwt b = decoder.decode(hub.serviceToken("c2-b-sender", "poc-sender-secret-b"));
        shape("service account token", a);
        PushCallerResult byA = push.check(PushCallerInput.token(URI.create(hub.issuer()), a.getAudience(), a.getClaims()));
        PushCallerResult byB = push.check(PushCallerInput.token(URI.create(hub.issuer()), b.getAudience(), b.getClaims()));
        assertNull(byA.refusal(), String.valueOf(byA.refusal()));
        assertEquals(C2_A, byA.identity().slotId());
        assertEquals(C2_B, byB.identity().slotId());
        Jwt person = token(ERIN);
        assertEquals(PushRefusal.IDN_PUSH_NOT_MACHINE, push.check(PushCallerInput.token(URI.create(hub.issuer()),
                person.getAudience(), person.getClaims())).refusal());
    }

    /** Check 7: e-mail-first sign-in sends each person to the right login system. */
    @Test
    void check7EmailFirstSendsEachPersonToTheirLoginSystem() {
        SignIn alice = new HubBrowser(hub).signIn(ALICE);
        SignIn erin = new HubBrowser(hub).signIn(ERIN);
        SignIn carol = new HubBrowser(hub).signIn(CAROL);
        assertTrue(alice.visited("c1-login") && !alice.visited("c2-login"), "customer 1 → its OIDC login: " + alice.path());
        assertTrue(erin.visited("c2-login") && !erin.visited("c1-login"), "customer 2 → its SAML login: " + erin.path());
        assertTrue(erin.path().contains("/realms/hub/broker/c2-saml/endpoint"), "SAML response posted to the hub");
        assertFalse(carol.visited("c1-login") || carol.visited("c2-login"), "customer 3: the hub's own password page");
        for (SignIn s : List.of(alice, erin, carol)) decoder.decode(s.accessToken());
    }

    /**
     * Check 8: a staff sign-in reaches the platform screens (one-time code required), and no customer sign-in can,
     * even one whose group has the staff group's name: today's platform grants go by group name alone (finding), so
     * the platform role must also require the staff Organization.
     */
    @Test
    void check8OnlyStaffReachThePlatform() {
        Jwt sam = token(SAM);
        assertEquals(Set.of("PLATFORM_OPERATOR"), platform.platformRoles(key, groups(sam)));
        assertEquals(List.of("ops"), sam.getClaimAsStringList("organization"));
        SignIn noCode = new HubBrowser(hub).signIn(new Person(SAM.email(), SAM.username(), SAM.password(), null));
        assertTrue(noCode.tokens().isEmpty(), "staff without the one-time code get no token: " + noCode.stoppedWith());

        assertEquals(Set.of(), platform.platformRoles(key, groups(token(ALICE))));
        assertEquals(Set.of(), platform.platformRoles(key, groups(token(CAROL))));
        Jwt carl = token(CARL);
        assertEquals(Set.of("PLATFORM_OPERATOR"), platform.platformRoles(key, groups(carl)),
                "FINDING: a customer 3 group named like the staff group gets the platform role on today's check");
        assertTrue(platformRolesWithinOrganization(carl).isEmpty());
        assertEquals(Set.of("PLATFORM_OPERATOR"), platformRolesWithinOrganization(sam));
    }

    // ---- probes: what the hub does in the cases the design must close -------------------------------------------

    /** Customer 1's login system names a person with an e-mail of customer 2's domain: the hub refuses it. */
    @Test
    void probeALoginSystemCannotSignInSomeoneOfAnotherCustomersDomain() {
        hub.addCustomerOneUser("mallory", "mallory@c2.example", "poc-pass-mallory");
        SignIn s = new HubBrowser(hub).signIn(new Person("someone@c1.example", "mallory", "poc-pass-mallory", null));
        assertTrue(s.tokens().isEmpty(), "no token");
        assertTrue(String.valueOf(s.stoppedWith()).contains("does not match"), s.stoppedWith());
    }

    /**
     * A hub account put into a second Organization (an administrator's mistake): the hub asks the person to pick one,
     * and the token names only the one picked. Membership of an Organization is what admits; the picked customer's
     * own grants still decide (here: none).
     */
    @Test
    void probeAPersonInTwoOrganizationsPicksOne() {
        hub.addMember("c1", "olga@c3.example");
        Person olga = Person.of("olga@c3.example", "poc-pass-olga");
        Jwt asC1 = decoder.decode(new HubBrowser(hub).choosing("c1").signIn(olga).accessToken());
        SignIn c3 = new HubBrowser(hub).choosing("c3").signIn(olga);
        assertTrue(c3.path().contains("picked organization c3"), "the hub asked which Organization: " + c3.path());
        Jwt asC3 = decoder.decode(c3.accessToken());
        assertEquals(List.of("c1"), asC1.getClaimAsStringList("organization"));
        assertEquals(List.of("c3"), asC3.getClaimAsStringList("organization"));
        Map<EntityId, Set<String>> today = memberships.authorizedEntities(URI.create(hub.issuer()), groups(asC1));
        assertEquals(Set.of(), withinOrganization(asC1, today).keySet(), "customer 1 grants nothing to \"Reviewers\"");
        assertEquals(Set.of(slot(C3_ONLY)), withinOrganization(asC3,
                memberships.authorizedEntities(URI.create(hub.issuer()), groups(asC3))).keySet());
    }

    /** The web client gets the Organization only when it asks for the scope: without it, refuse. */
    @Test
    void probeNoOrganizationScopeNoAdmission() {
        Jwt sam = token(SAM);
        Map<String, Object> claims = new LinkedHashMap<>(sam.getClaims());
        claims.remove("organization");
        Jwt without = new Jwt(sam.getTokenValue(), sam.getIssuedAt(), sam.getExpiresAt(), sam.getHeaders(), claims);
        assertThrows(IdentityAdmissionException.class, () -> withinOrganization(without, Map.of()));
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    /** One sign-in per person and run: the hub accepts each one-time code once, so staff cannot sign in twice in 30 s. */
    private static final Map<Person, Jwt> TOKENS = new java.util.concurrent.ConcurrentHashMap<>();

    private static Jwt token(Person person) {
        return TOKENS.computeIfAbsent(person, HubProofOfConceptTest::signedIn);
    }

    private static Jwt signedIn(Person person) {
        Jwt jwt = decoder.decode(new HubBrowser(hub).signIn(person).accessToken());
        AuthenticatedIdentity id = new OidcJwtIdentityNormalizer(PROVIDER, new IdentityClaimConfig(null, null, null,
                null)).normalize(jwt);
        assertEquals(hub.issuer(), id.issuer());
        shape("person token", jwt);
        return jwt;
    }

    private static Object groups(Jwt jwt) {
        return jwt.getClaims().get("groups");
    }

    private static Map<EntityId, Set<String>> admittedWithinOrganization(Person person) {
        Jwt jwt = token(person);
        return withinOrganization(jwt, memberships.authorizedEntities(URI.create(hub.issuer()), groups(jwt)));
    }

    /** The prototype of item 4: exactly one Organization, known to the registry; only that customer's entities. */
    private static Map<EntityId, Set<String>> withinOrganization(Jwt jwt, Map<EntityId, Set<String>> authorized) {
        String tenant = customerOf(jwt);
        Map<EntityId, Set<String>> out = new LinkedHashMap<>();
        authorized.forEach((entity, roles) -> {
            if (store.entity(entity.value()).map(e -> e.tenantId().equals(tenant)).orElse(false)) out.put(entity, roles);
        });
        return out;
    }

    private static Set<String> platformRolesWithinOrganization(Jwt jwt) {
        return customerOf(jwt).equals(OPS) ? platform.platformRoles(key, groups(jwt)) : Set.of();
    }

    private static String customerOf(Jwt jwt) {
        Object org = jwt.getClaims().get("organization");
        if (!(org instanceof List<?> list) || list.size() != 1 || !ORGANIZATIONS.containsKey(String.valueOf(list.get(0)))) {
            throw new IdentityAdmissionException(IdentityAdmissionException.Reason.NO_VERIFIED_MEMBERSHIP,
                    "The token names no single known Organization");
        }
        return ORGANIZATIONS.get(String.valueOf(list.get(0)));
    }

    private static EntityId slot(String slotId) {
        return EntityId.of(com.documentplatform.identity.EntityUuid.fromSlotId(slotId));
    }

    /** Records which claims a token has and their JSON types (never the values). */
    private static void shape(String what, Object tokenOrValue) {
        if (tokenOrValue instanceof Jwt jwt) {
            Map<String, String> types = new TreeMap<>();
            jwt.getClaims().forEach((k, v) -> types.put(k, v instanceof List<?> l
                    ? "list of " + (l.isEmpty() ? "?" : l.get(0).getClass().getSimpleName())
                    : v instanceof Map<?, ?> ? "object" : v == null ? "null" : v.getClass().getSimpleName()));
            SHAPES.put(what, types);
        } else {
            SHAPES.put(what, tokenOrValue instanceof List<?> l ? "list of " + l.size() : String.valueOf(tokenOrValue));
        }
    }
}
