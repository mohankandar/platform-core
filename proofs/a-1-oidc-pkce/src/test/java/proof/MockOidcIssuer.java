package proof;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A made-up OIDC issuer on 127.0.0.1 for the proof: authorize (approves at once), token (checks the client, the
 * redirect URI and the PKCE S256 verifier), JWKS. Switches for the refusal cases. Nothing here is product code.
 */
final class MockOidcIssuer implements AutoCloseable {

    static final String CLIENT_ID = "made-up-client";
    static final String CLIENT_SECRET = "made-up-secret-not-real";

    private final HttpServer server;
    private final RSAKey key;
    private final RSAKey otherKey;
    private final Map<String, Map<String, String>> codes = new ConcurrentHashMap<>();

    final AtomicInteger jwksCalls = new AtomicInteger();
    final AtomicInteger tokenCalls = new AtomicInteger();
    final AtomicInteger pkceVerified = new AtomicInteger();
    volatile Map<String, String> lastAuthorize = Map.of();

    volatile boolean wrongNonce;
    volatile boolean signWithOtherKey;
    volatile String issParameter; // null: the issuer itself

    MockOidcIssuer() throws Exception {
        key = new RSAKeyGenerator(2048).keyID("k1").generate();
        otherKey = new RSAKeyGenerator(2048).keyID("k1").generate();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/authorize", this::authorize);
        server.createContext("/token", this::token);
        server.createContext("/jwks", this::jwks);
        server.start();
    }

    String issuer() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void reset() {
        wrongNonce = false;
        signWithOtherKey = false;
        issParameter = null;
    }

    private void authorize(HttpExchange ex) throws IOException {
        Map<String, String> q = parse(ex.getRequestURI().getRawQuery());
        lastAuthorize = q;
        String code = UUID.randomUUID().toString();
        codes.put(code, q);
        String location = q.get("redirect_uri") + "?code=" + enc(code) + "&state=" + enc(q.get("state"))
                + "&iss=" + enc(issParameter == null ? issuer() : issParameter);
        ex.getResponseHeaders().add("Location", location);
        ex.sendResponseHeaders(302, -1);
        ex.close();
    }

    private void token(HttpExchange ex) throws IOException {
        tokenCalls.incrementAndGet();
        Map<String, String> form = parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String basic = "Basic " + Base64.getEncoder().encodeToString(
                (CLIENT_ID + ":" + CLIENT_SECRET).getBytes(StandardCharsets.UTF_8));
        Map<String, String> auth = codes.remove(form.getOrDefault("code", ""));
        if (!basic.equals(ex.getRequestHeaders().getFirst("Authorization"))) {
            answer(ex, 401, "{\"error\":\"invalid_client\"}");
            return;
        }
        if (auth == null || !auth.get("redirect_uri").equals(form.get("redirect_uri"))
                || !"S256".equals(auth.get("code_challenge_method")) || form.get("code_verifier") == null
                || !s256(form.get("code_verifier")).equals(auth.get("code_challenge"))) {
            answer(ex, 400, "{\"error\":\"invalid_grant\"}");
            return;
        }
        pkceVerified.incrementAndGet();
        try {
            Instant now = Instant.now();
            JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(issuer()).subject("person-made-up-1")
                    .audience(CLIENT_ID).issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(300)))
                    .claim("nonce", wrongNonce ? "not-the-nonce" : auth.get("nonce"))
                    .claim("groups", List.of("5e3a1c9f-2b7d-4e80-9a61-0c4d8f2b7e13")).build();
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("k1")
                    .type(JOSEObjectType.JWT).build(), claims);
            jwt.sign(new RSASSASigner(signWithOtherKey ? otherKey : key));
            answer(ex, 200, "{\"access_token\":\"made-up-access\",\"token_type\":\"Bearer\",\"expires_in\":300,"
                    + "\"scope\":\"openid\",\"id_token\":\"" + jwt.serialize() + "\"}");
        } catch (Exception e) {
            answer(ex, 500, "{\"error\":\"server_error\"}");
        }
    }

    private void jwks(HttpExchange ex) throws IOException {
        jwksCalls.incrementAndGet();
        answer(ex, 200, new JWKSet(key.toPublicJWK()).toString());
    }

    private static void answer(HttpExchange ex, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, body.length);
        ex.getResponseBody().write(body);
        ex.close();
    }

    static Map<String, String> parse(String raw) {
        Map<String, String> m = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) return m;
        for (String pair : raw.split("&")) {
            int i = pair.indexOf('=');
            String k = URLDecoder.decode(i < 0 ? pair : pair.substring(0, i), StandardCharsets.UTF_8);
            String v = i < 0 ? "" : URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8);
            m.put(k, v);
        }
        return m;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String s256(String verifier) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(d);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
