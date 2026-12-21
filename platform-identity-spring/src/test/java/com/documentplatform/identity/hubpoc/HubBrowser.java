package com.documentplatform.identity.hubpoc;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A person's browser for the proof of concept: the hub's web client signs in with Authorization Code + PKCE, the
 * person types their e-mail, then whatever page the hub sends them to (the hub's own password and one-time code pages,
 * or their customer's login system through OIDC or SAML POST forms). Cookies are kept per path, as a browser does:
 * every realm sets its own {@code AUTH_SESSION_ID}.
 */
final class HubBrowser {

    static final String REDIRECT = "http://127.0.0.1:1/callback";
    private static final Pattern FORM = Pattern.compile("<form\\b([^>]*)>(.*?)</form>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern INPUT = Pattern.compile("<input\\b([^>]*)>", Pattern.CASE_INSENSITIVE);

    /** Who signs in: the e-mail typed at the hub, the user name and password at the login page, the TOTP key. */
    record Person(String email, String username, String password, String totpKey) {
        static Person of(String email, String password) {
            return new Person(email, email, password, null);
        }
    }

    /** The outcome: the hub's tokens (or its error), the realms the browser went through, a message shown. */
    record SignIn(Map<String, Object> tokens, List<String> path, String stoppedWith) {
        String accessToken() {
            Object t = tokens.get("access_token");
            if (t == null) throw new AssertionError("no token; path " + path + ", stopped with " + stoppedWith);
            return t.toString();
        }

        boolean visited(String realm) {
            return path.stream().anyMatch(p -> p.startsWith("/realms/" + realm + "/"));
        }
    }

    private final HubKeycloak hub;
    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10)).build();
    private final Map<String, String[]> cookies = new LinkedHashMap<>(); // name|path -> {name, value, path}

    private String organizationChoice;

    HubBrowser(HubKeycloak hub) {
        this.hub = hub;
    }

    /** The Organization to pick when the hub asks a person who is in several (by its alias, as the page shows it). */
    HubBrowser choosing(String organizationAlias) {
        this.organizationChoice = organizationAlias;
        return this;
    }

    SignIn signIn(Person person) {
        String verifier = random();
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(verifier));
        String url = hub.issuer() + "/protocol/openid-connect/auth?" + form(Map.of("client_id", "poc-web",
                "redirect_uri", REDIRECT, "response_type", "code", "scope", "openid organization", "state", "s1",
                "code_challenge", challenge, "code_challenge_method", "S256"));
        String method = "GET";
        String body = null;
        List<String> path = new ArrayList<>();
        String lastForm = null;
        for (int step = 0; step < 25; step++) {
            HttpResponse<String> r = send(url, method, body);
            path.add(URI.create(url).getPath());
            if (r.statusCode() >= 300 && r.statusCode() < 400) {
                String location = URI.create(url).resolve(r.headers().firstValue("Location").orElseThrow()).toString();
                if (location.startsWith(REDIRECT)) {
                    return new SignIn(exchange(query(location, "code"), verifier), path, null);
                }
                url = location;
                method = "GET";
                body = null;
                continue;
            }
            String html = r.body();
            Matcher f = FORM.matcher(html);
            String action = null;
            String inner = null;
            while (f.find()) {
                Matcher a = Pattern.compile("action=\"([^\"]*)\"").matcher(f.group(1));
                if (a.find()) {
                    action = unescape(a.group(1));
                    inner = f.group(2);
                    break;
                }
            }
            if (action == null) return new SignIn(Map.of(), path, message(html));
            Map<String, String> fields = new LinkedHashMap<>();
            Matcher i = INPUT.matcher(inner);
            while (i.find()) {
                String name = attr(i.group(1), "name");
                if (name == null) continue;
                String type = attr(i.group(1), "type");
                switch (name) {
                    case "username" -> fields.put(name, url.contains("/realms/hub/") ? person.email() : person.username());
                    case "password" -> fields.put(name, person.password());
                    case "otp" -> fields.put(name, person.totpKey() == null ? "000000" : totp(person.totpKey()));
                    default -> {
                        if (type == null || type.equalsIgnoreCase("hidden") || type.equalsIgnoreCase("text")
                                || type.equalsIgnoreCase("email")) {
                            String value = attr(i.group(1), "value");
                            fields.put(name, value == null ? "" : unescape(value));
                        }
                    }
                }
            }
            // A person in several Organizations picks one: one button per Organization, its value the alias.
            Matcher org = Pattern.compile("<(input|button)\\b([^>]*name=\"kc\\.org\"[^>]*)>").matcher(inner);
            String firstOrg = null;
            while (org.find()) {
                String value = attr(org.group(2), "value");
                if (firstOrg == null) firstOrg = value;
                if (value != null && value.equals(organizationChoice)) fields.put("kc.org", value);
            }
            if (firstOrg != null) {
                fields.putIfAbsent("kc.org", firstOrg);
                path.add("picked organization " + fields.get("kc.org"));
            }
            String thisForm = URI.create(url).getPath() + fields.keySet();
            if (thisForm.equals(lastForm)) {
                return new SignIn(Map.of(), path, message(html)); // the same form again: the hub refused it
            }
            lastForm = thisForm;
            url = URI.create(url).resolve(action).toString();
            method = "POST";
            body = form(fields);
        }
        throw new AssertionError("too many steps: " + path);
    }

    private Map<String, Object> exchange(String code, String verifier) {
        try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(hub.issuer()
                            + "/protocol/openid-connect/token"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form(Map.of("grant_type", "authorization_code",
                            "client_id", "poc-web", "code", code, "redirect_uri", REDIRECT,
                            "code_verifier", verifier)))).build(), HttpResponse.BodyHandlers.ofString());
            return HubKeycloak.json(r.body());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private HttpResponse<String> send(String url, String method, String body) {
        String requestPath = URI.create(url).getPath();
        StringJoiner cookie = new StringJoiner("; ");
        for (String[] c : cookies.values()) {
            if (requestPath.startsWith(c[2])) cookie.add(c[0] + "=" + c[1]);
        }
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url));
        if (cookie.length() > 0) b.header("Cookie", cookie.toString());
        if (body != null) b.header("Content-Type", "application/x-www-form-urlencoded");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        try {
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            for (String set : r.headers().allValues("Set-Cookie")) {
                String[] parts = set.split(";");
                int eq = parts[0].indexOf('=');
                String name = parts[0].substring(0, eq).trim();
                String value = parts[0].substring(eq + 1).trim();
                String path = "/";
                boolean expired = false;
                for (String p : parts) {
                    String t = p.trim().toLowerCase();
                    if (t.startsWith("path=")) path = p.trim().substring(5);
                    if (t.equals("max-age=0") || t.startsWith("expires=thu, 01 jan 1970")) expired = true;
                }
                if (expired) cookies.remove(name + "|" + path);
                else cookies.put(name + "|" + path, new String[]{name, value, path});
            }
            return r;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** RFC 6238 with the hub's default policy (HmacSHA1, 6 digits, 30 s); Keycloak keys the HMAC with the stored text. */
    static String totp(String key) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            byte[] h = mac.doFinal(ByteBuffer.allocate(8).putLong(System.currentTimeMillis() / 1000 / 30).array());
            int o = h[h.length - 1] & 0xf;
            int bin = ((h[o] & 0x7f) << 24) | ((h[o + 1] & 0xff) << 16) | ((h[o + 2] & 0xff) << 8) | (h[o + 3] & 0xff);
            return String.format("%06d", bin % 1_000_000);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String message(String html) {
        String text = html.replaceAll("(?is)<script\\b.*?</script>", " ").replaceAll("(?is)<style\\b.*?</style>", " ")
                .replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ");
        if (System.getProperty("platform.hubpoc.pages") != null) {
            StringBuilder b = new StringBuilder(text.length() > 600 ? text.substring(0, 600) : text);
            Matcher links = Pattern.compile("(href|name|action)=\"([^\"]*)\"").matcher(html);
            while (links.find()) if (links.group(2).contains("login-actions") || links.group(1).equals("name")) b.append(" | ").append(links.group(1)).append('=').append(links.group(2));
            return b.toString();
        }
        for (String hint : List.of("does not match", "Invalid", "invalid", "error", "not allowed", "expired")) {
            int at = text.indexOf(hint);
            if (at >= 0) return text.substring(Math.max(0, at - 80), Math.min(text.length(), at + 80)).trim();
        }
        return text.length() > 160 ? text.substring(0, 160) : text;
    }

    private static String attr(String tag, String name) {
        Matcher m = Pattern.compile("\\b" + name + "=\"([^\"]*)\"").matcher(tag);
        return m.find() ? m.group(1) : null;
    }

    private static String unescape(String s) {
        return s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#x3D;", "=").replace("&#39;", "'")
                .replace("&lt;", "<").replace("&gt;", ">");
    }

    private static String query(String url, String name) {
        for (String p : URI.create(url).getRawQuery().split("&")) {
            if (p.startsWith(name + "=")) return java.net.URLDecoder.decode(p.substring(name.length() + 1),
                    StandardCharsets.UTF_8);
        }
        throw new AssertionError("no " + name + " in " + url);
    }

    private static String form(Map<String, String> fields) {
        StringJoiner j = new StringJoiner("&");
        fields.forEach((k, v) -> j.add(URLEncoder.encode(k, StandardCharsets.UTF_8) + "="
                + URLEncoder.encode(v == null ? "" : v, StandardCharsets.UTF_8)));
        return j.toString();
    }

    private static String random() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.US_ASCII));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
