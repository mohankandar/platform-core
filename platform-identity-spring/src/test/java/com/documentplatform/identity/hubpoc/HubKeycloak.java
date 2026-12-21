package com.documentplatform.identity.hubpoc;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import com.nimbusds.jose.util.JSONArrayUtils;
import com.nimbusds.jose.util.JSONObjectUtils;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;

import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Hub proof of concept: one throwaway Keycloak 26.8.2 test container with three made-up realms. {@code hub} is the
 * login hub (Organizations, email-first sign-in); {@code c1-login} stands in for customer 1's OIDC login system and
 * {@code c2-login} for customer 2's SAML one. The hub's links to them are made through the admin REST API, as the
 * set-up command would make them.
 *
 * <p>Keycloak listens on the same port inside and outside the container, so every address (front channel through
 * the test's browser, back channel inside the container) is the same. All names, passwords and keys are made up for
 * this test.
 */
final class HubKeycloak implements AutoCloseable {

    static final String ADMIN = "poc-admin";
    static final String ADMIN_PASSWORD = "poc-admin-pass";

    final int port = freePort();
    final String base = "http://localhost:" + port;
    private final GenericContainer<?> container;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private String adminToken;

    HubKeycloak() {
        container = new GenericContainer<>("quay.io/keycloak/keycloak:26.8.2")
                .withEnv("KC_HTTP_PORT", String.valueOf(port))
                .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", ADMIN)
                .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", ADMIN_PASSWORD)
                .withExposedPorts(port)
                .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
                        new PortBinding(Ports.Binding.bindIpAndPort("127.0.0.1", port), new ExposedPort(port))))
                .withCommand("start-dev", "--import-realm")
                .waitingFor(Wait.forHttp("/realms/hub/.well-known/openid-configuration").forPort(port)
                        .withStartupTimeout(Duration.ofMinutes(3)));
        for (String realm : List.of("hub-realm.json", "c1-login-realm.json", "c2-login-realm.json")) {
            container.withCopyToContainer(Transferable.of(resource(realm).replace("__BASE__", base)),
                    "/opt/keycloak/data/import/" + realm);
        }
    }

    HubKeycloak start() {
        container.start();
        adminToken = adminToken();
        linkCustomerLoginSystems();
        return this;
    }

    String issuer() {
        return base + "/realms/hub";
    }

    @Override
    public void close() {
        container.stop();
    }

    // ---- the hub's set-up, as the set-up command would do it --------------------------------------------------

    private void linkCustomerLoginSystems() {
        // Customer 1: an OIDC identity provider.
        String c1 = base + "/realms/c1-login/protocol/openid-connect";
        Map<String, Object> oidc = new LinkedHashMap<>();
        oidc.put("authorizationUrl", c1 + "/auth");
        oidc.put("tokenUrl", c1 + "/token");
        oidc.put("jwksUrl", c1 + "/certs");
        oidc.put("issuer", base + "/realms/c1-login");
        oidc.put("useJwksUrl", "true");
        oidc.put("validateSignature", "true");
        oidc.put("clientId", "hub-broker");
        oidc.put("clientSecret", "poc-broker-secret-1");
        oidc.put("clientAuthMethod", "client_secret_post");
        oidc.put("defaultScope", "openid profile email");
        oidc.put("pkceEnabled", "true");
        oidc.put("pkceMethod", "S256");
        oidc.put("syncMode", "FORCE");
        admin("POST", "/identity-provider/instances", Map.of("alias", "c1-oidc", "providerId", "oidc",
                "enabled", true, "trustEmail", true, "config", oidc));
        groupMapper("c1-oidc", "oidc-advanced-group-idp-mapper", "claims", "are.claim.values.regex",
                "Supervisors", "/c1/Supervisors");

        // Customer 2: a SAML identity provider, read from the customer's own metadata (signing certificate included).
        Map<String, Object> saml = new LinkedHashMap<>(json(admin("POST", "/identity-provider/import-config",
                Map.of("providerId", "saml", "fromUrl", base + "/realms/c2-login/protocol/saml/descriptor"))));
        saml.put("entityId", issuer());
        saml.put("nameIDPolicyFormat", "urn:oasis:names:tc:SAML:1.1:nameid-format:emailAddress");
        saml.put("principalType", "SUBJECT");
        saml.put("postBindingResponse", "true");
        saml.put("postBindingAuthnRequest", "true");
        saml.put("validateSignature", "true");
        saml.put("wantAssertionsSigned", "true");
        saml.put("syncMode", "FORCE");
        admin("POST", "/identity-provider/instances", Map.of("alias", "c2-saml", "providerId", "saml",
                "enabled", true, "trustEmail", true, "config", saml));
        for (String group : List.of("Supervisors", "Entity-A-Staff", "Entity-B-Staff")) {
            groupMapper("c2-saml", "saml-advanced-group-idp-mapper", "attributes", "are.attribute.values.regex",
                    group, "/c2/" + group);
        }
        for (String attribute : List.of("email", "firstName", "lastName")) {
            admin("POST", "/identity-provider/instances/c2-saml/mappers", Map.of("name", attribute,
                    "identityProviderAlias", "c2-saml", "identityProviderMapper", "saml-user-attribute-idp-mapper",
                    "config", Map.of("syncMode", "FORCE", "attribute.name", attribute, "user.attribute", attribute)));
        }

        // One Organization per customer, plus one for our own staff. Email-first routing is set on the domain.
        organization("c1", "c1.example", "c1-oidc", List.of());
        organization("c2", "c2.example", "c2-saml", List.of());
        organization("c3", "c3.example", null, List.of("carol@c3.example", "carl@c3.example", "olga@c3.example"));
        organization("ops", "ops.example", null, List.of("sam@ops.example"));
    }

    private void groupMapper(String idp, String type, String listKey, String regexKey, String value, String group) {
        admin("POST", "/identity-provider/instances/" + idp + "/mappers", Map.of(
                "name", "group-" + value, "identityProviderAlias", idp, "identityProviderMapper", type,
                "config", Map.of("syncMode", "FORCE", regexKey, "false", "group", group,
                        listKey, JSONArrayUtils.toJSONString(List.of(Map.of("key", "groups", "value", value))))));
    }

    private void organization(String alias, String domain, String idp, List<String> members) {
        String location = adminWithLocation("/organizations", Map.of("name", alias, "alias", alias, "enabled", true,
                "domains", List.of(Map.of("name", domain, "verified", true))));
        String id = location.substring(location.lastIndexOf('/') + 1);
        if (idp != null) {
            adminRaw("POST", "/organizations/" + id + "/identity-providers", "\"" + idp + "\"");
            // Keycloak 26.8: the domain names the identity provider and asks for the redirect (the older
            // kc.org.domain / kc.org.broker.redirect.mode.email-matches keys on the provider are not used).
            Map<String, Object> org = new LinkedHashMap<>(json(admin("GET", "/organizations/" + id, null)));
            org.put("domains", List.of(Map.of("name", domain, "verified", true, "identityProviderAlias", idp,
                    "autoRedirect", true)));
            admin("PUT", "/organizations/" + id, org);
        }
        for (String member : members) {
            String user = String.valueOf(jsonList(admin("GET", "/users?exact=true&username="
                    + URLEncoder.encode(member, StandardCharsets.UTF_8), null)).get(0).get("id"));
            adminRaw("POST", "/organizations/" + id + "/members", "\"" + user + "\"");
        }
    }

    /** Adds a user who is already in one Organization to another (an administrator's mistake). */
    void addMember(String organizationAlias, String username) {
        String org = String.valueOf(jsonList(admin("GET", "/organizations?exact=true&search=" + organizationAlias,
                null)).get(0).get("id"));
        String user = String.valueOf(jsonList(admin("GET", "/users?exact=true&username="
                + URLEncoder.encode(username, StandardCharsets.UTF_8), null)).get(0).get("id"));
        adminRaw("POST", "/organizations/" + org + "/members", "\"" + user + "\"");
    }

    /** Adds a user to customer 1's own login system (realm {@code c1-login}). */
    void addCustomerOneUser(String username, String email, String password) {
        adminIn("c1-login", "POST", "/users", JSONObjectUtils.toJSONString(Map.of("username", username,
                "email", email, "emailVerified", true, "firstName", "Made", "lastName", "Up", "enabled", true,
                "groups", List.of("/Supervisors"), "credentials", List.of(Map.of("type", "password",
                        "value", password, "temporary", false)))));
    }

    /** A client-credentials token of one of the hub's service accounts. */
    String serviceToken(String clientId, String secret) {
        HttpResponse<String> r = send(HttpRequest.newBuilder(URI.create(issuer() + "/protocol/openid-connect/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials&client_id=" + clientId
                        + "&client_secret=" + secret)).build());
        return String.valueOf(json(r.body()).get("access_token"));
    }

    // ---- plumbing -----------------------------------------------------------------------------------------------

    private String adminToken() {
        HttpResponse<String> r = send(HttpRequest.newBuilder(URI.create(base
                        + "/realms/master/protocol/openid-connect/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=password&client_id=admin-cli&username=" + ADMIN
                        + "&password=" + ADMIN_PASSWORD)).build());
        return String.valueOf(json(r.body()).get("access_token"));
    }

    private String admin(String method, String path, Object body) {
        return adminRaw(method, path, body == null ? null
                : body instanceof List<?> l ? JSONArrayUtils.toJSONString(l)
                : JSONObjectUtils.toJSONString(cast(body)));
    }

    private String adminRaw(String method, String path, String body) {
        return adminIn("hub", method, path, body);
    }

    private String adminIn(String realm, String method, String path, String body) {
        HttpResponse<String> r = send(adminRequest(realm, method, path, body));
        return r.body();
    }

    private String adminWithLocation(String path, Map<String, Object> body) {
        HttpResponse<String> r = send(adminRequest("hub", "POST", path, JSONObjectUtils.toJSONString(body)));
        return r.headers().firstValue("Location").orElseThrow();
    }

    private HttpRequest adminRequest(String realm, String method, String path, String body) {
        return HttpRequest.newBuilder(URI.create(base + "/admin/realms/" + realm + path))
                .header("Authorization", "Bearer " + adminToken).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            HttpResponse<String> r = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() >= 300) {
                throw new IllegalStateException(request.method() + " " + request.uri().getPath() + " -> "
                        + r.statusCode() + " " + r.body());
            }
            return r;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Object o) {
        return (Map<String, Object>) o;
    }

    static Map<String, Object> json(String text) {
        try {
            return JSONObjectUtils.parse(text);
        } catch (java.text.ParseException e) {
            throw new IllegalStateException("not a JSON object: " + text, e);
        }
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> jsonList(String text) {
        try {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object o : JSONArrayUtils.parse(text)) out.add((Map<String, Object>) o);
            return out;
        } catch (java.text.ParseException e) {
            throw new IllegalStateException("not a JSON array: " + text, e);
        }
    }

    private static String resource(String name) {
        try (InputStream in = HubKeycloak.class.getResourceAsStream("/hubpoc/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int freePort() {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
