package proof;

import com.documentplatform.outbound.Installation;
import com.documentplatform.outbound.Outbound;
import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.oidc.authentication.OidcIdTokenDecoderFactory;
import org.springframework.security.oauth2.client.oidc.authentication.OidcIdTokenValidator;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.web.client.RestClient;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The app side of proof 1, all on Spring Security's own login and code-exchange filters: registrations read from the
 * database when used, PKCE S256 and nonce, ID-token keys fetched through platform-outbound, 60 s clock skew, and one
 * small filter of ours in front of the callback for RFC 9207 {@code iss}.
 */
@SpringBootApplication
public class ProofApp {

    static final AtomicInteger JWKS_THROUGH_OUTBOUND = new AtomicInteger();

    /** One registration per row of {@code login_connection}, read when used (no cache in the proof). */
    @Bean
    ClientRegistrationRepository connections(JdbcTemplate jdbc) {
        return id -> jdbc.query("select * from login_connection where id = ? and status = 'ACTIVE'", rs -> {
            if (!rs.next()) return null;
            return ClientRegistration.withRegistrationId(rs.getString("id"))
                    .clientId(rs.getString("client_id"))
                    .clientSecret(resolveSecret(rs.getString("client_secret_ref")))
                    .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                    .scope("openid")
                    .issuerUri(rs.getString("issuer"))
                    .authorizationUri(rs.getString("issuer") + "/authorize")
                    .tokenUri(rs.getString("issuer") + "/token")
                    .jwkSetUri(rs.getString("issuer") + "/jwks")
                    .userNameAttributeName("sub")
                    .build();
        }, id);
    }

    /** Stands for the SecretResolver: the row holds a reference, never the secret. */
    private static String resolveSecret(String ref) {
        if (!"secret:made-up".equals(ref)) throw new IllegalStateException("unknown secret reference");
        return MockOidcIssuer.CLIENT_SECRET;
    }

    @Bean
    Outbound outbound() {
        // The mock issuer is on 127.0.0.1 over http: allowed only with internal addresses, as on premises.
        return new Outbound(Installation.onPremises().withInternalAddresses(true));
    }

    /** Picked up by oauth2Login for the ID token: keys through Outbound, issuer / audience / nonce, 60 s skew. */
    @Bean
    JwtDecoderFactory<ClientRegistration> idTokenDecoders(Outbound outbound) {
        return registration -> {
            NimbusJwtDecoder decoder = NimbusJwtDecoder
                    .withJwkSource(new OutboundJwks(outbound, URI.create(registration.getProviderDetails().getJwkSetUri())))
                    .jwsAlgorithm(SignatureAlgorithm.RS256).build();
            decoder.setClaimSetConverter(OidcIdTokenDecoderFactory.createDefaultClaimTypeConverter());
            OidcIdTokenValidator oidc = new OidcIdTokenValidator(registration);
            oidc.setClockSkew(Duration.ofSeconds(60));
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                    new JwtTimestampValidator(Duration.ofSeconds(60)), oidc));
            return decoder;
        };
    }

    @Bean
    SecurityFilterChain chain(HttpSecurity http, ClientRegistrationRepository connections, Outbound outbound)
            throws Exception {
        // Spring's own token client and converters; only the transport is Outbound.
        var tokenClient = new RestClientAuthorizationCodeTokenResponseClient();
        tokenClient.setRestClient(RestClient.builder()
                .requestFactory(new OutboundRequestFactory(outbound))
                .configureMessageConverters(c -> c.addCustomConverter(new FormHttpMessageConverter())
                        .addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
                .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler())
                .build());
        var resolver = new DefaultOAuth2AuthorizationRequestResolver(connections, "/oauth2/authorization");
        resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        // No saved request: the pre-login session holds the OIDC request only; the SPA keeps its own return path.
        http.requestCache(c -> c.requestCache(new NullRequestCache()))
                .authorizeHttpRequests(a -> a.requestMatchers("/pre").permitAll().anyRequest().authenticated())
                .oauth2Login(o -> o
                        .authorizationEndpoint(e -> e.authorizationRequestResolver(resolver))
                        .tokenEndpoint(t -> t.accessTokenResponseClient(tokenClient))
                        .failureHandler((req, res, ex) -> {
                            String code = ex instanceof OAuth2AuthenticationException o2
                                    ? o2.getError().getErrorCode() : ex.getClass().getSimpleName();
                            res.setStatus(401);
                            res.getWriter().write("refused:" + code);
                        }))
                .addFilterBefore(new CallbackConnectionCheck(connections), OAuth2LoginAuthenticationFilter.class);
        return http.build();
    }

    /**
     * The callback stays on the connection that started it (design E C2, IdP mix-up): the connection in the callback
     * path must be the one stored with {@code state}, and RFC 9207 {@code iss}, when sent, must be its issuer.
     * Spring Security 7.2 checks neither (seen in this proof: it takes the stored connection and signs in). This
     * filter only reads the stored request and refuses; Spring's own filters are not copied or replaced.
     */
    static final class CallbackConnectionCheck extends OncePerRequestFilter {
        private static final String PREFIX = "/login/oauth2/code/";
        private final ClientRegistrationRepository connections;
        private final HttpSessionOAuth2AuthorizationRequestRepository requests =
                new HttpSessionOAuth2AuthorizationRequestRepository();

        CallbackConnectionCheck(ClientRegistrationRepository connections) {
            this.connections = connections;
        }

        @Override
        protected boolean shouldNotFilter(HttpServletRequest request) {
            return !request.getRequestURI().startsWith(PREFIX);
        }

        @Override
        protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                throws ServletException, IOException {
            OAuth2AuthorizationRequest stored = requests.loadAuthorizationRequest(req);
            if (stored != null) {
                String id = stored.getAttribute("registration_id");
                String inPath = req.getRequestURI().substring(PREFIX.length());
                String iss = req.getParameter("iss");
                String refusal = null;
                if (id == null || !id.equals(inPath)) {
                    refusal = "connection_mismatch";
                } else if (iss != null) {
                    ClientRegistration connection = connections.findByRegistrationId(id);
                    if (connection == null || !connection.getProviderDetails().getIssuerUri().equals(iss)) {
                        refusal = "iss_mismatch";
                    }
                }
                if (refusal != null) {
                    requests.removeAuthorizationRequest(req, res); // single use: the state cannot be tried again
                    res.setStatus(401);
                    res.getWriter().write("refused:" + refusal);
                    return;
                }
            }
            chain.doFilter(req, res);
        }
    }

    /** JWKS through the platform's outbound guard (address checks, no redirects, size limit, timeouts). */
    static final class OutboundJwks implements JWKSource<SecurityContext> {
        private final Outbound outbound;
        private final URI uri;

        OutboundJwks(Outbound outbound, URI uri) {
            this.outbound = outbound;
            this.uri = uri;
        }

        @Override
        public List<JWK> get(JWKSelector selector, SecurityContext context) throws KeySourceException {
            try {
                Outbound.Answer answer = outbound.send(new Outbound.Call("GET", uri, List.of(),
                        HttpRequest.BodyPublishers.noBody(), Duration.ofSeconds(5)), Duration.ofSeconds(5),
                        512 * 1024, false);
                if (answer.status() != 200 || answer.tooLarge()) {
                    throw new KeySourceException("JWKS answered " + answer.status());
                }
                JWKS_THROUGH_OUTBOUND.incrementAndGet();
                return selector.select(JWKSet.parse(new String(answer.body(), StandardCharsets.UTF_8)));
            } catch (Outbound.Failure f) {
                throw new KeySourceException("JWKS refused: " + f.code());
            } catch (java.text.ParseException e) {
                throw new KeySourceException("JWKS not readable");
            }
        }
    }

    @RestController
    static class Pages {
        @GetMapping("/private")
        String privatePage(@AuthenticationPrincipal OidcUser user) {
            return "signed-in:" + user.getSubject() + ":" + user.getClaimAsStringList("groups");
        }

        /** Evidence only: the current session (never created here) and its attribute names. */
        @GetMapping("/pre")
        String pre(HttpServletRequest request) {
            HttpSession s = request.getSession(false);
            return s == null ? "none" : s.getId() + ":" + Collections.list(s.getAttributeNames());
        }
    }
}
