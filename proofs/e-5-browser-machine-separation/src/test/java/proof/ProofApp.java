package proof;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.security.interfaces.RSAPublicKey;
import java.util.List;

/**
 * Proof 5: three chains split by {@code securityMatcher} only, plus a fourth that denies everything else.
 * <ol>
 *   <li><b>public sign-in</b> ({@code /sign-in/**}, health): open; the stand-in callback makes the session. Proof 1
 *       covered the real OIDC callback;</li>
 *   <li><b>machine</b> ({@code /api/machine/**}): bearer tokens only, stateless, never reads or makes a session;
 *       an ID token or a token for the web client is refused;</li>
 *   <li><b>browser</b> ({@code /api/**}, {@code /app/**}): the session only; a request carrying a bearer token is
 *       refused, even with a valid session; CSRF on;</li>
 *   <li><b>everything else</b>: denied, the actuator included (health is in chain 1).</li>
 * </ol>
 */
@SpringBootApplication
public class ProofApp {
    static final String ISSUER = "https://issuer.example.test/realms/alpha";
    static final String MACHINE_AUDIENCE = "doc-api";
    static final String WEB_CLIENT_ID = "doc-web";

    static final String[] PUBLIC = {"/sign-in/**", "/actuator/health", "/actuator/health/liveness",
            "/actuator/health/readiness"};
    static final String[] MACHINE = {"/api/machine/**"};
    static final String[] BROWSER = {"/api/**", "/app/**"};

    @Bean
    @Order(1)
    SecurityFilterChain publicSignIn(HttpSecurity http) throws Exception {
        http.securityMatcher(PUBLIC)
                .authorizeHttpRequests(a -> a.anyRequest().permitAll())
                .csrf(c -> c.disable()) // the real callback is protected by state and nonce (proof 1)
                .requestCache(r -> r.disable());
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain machine(HttpSecurity http, JwtDecoder machineTokens) throws Exception {
        http.securityMatcher(MACHINE)
                .authorizeHttpRequests(a -> a.anyRequest().authenticated())
                .oauth2ResourceServer(o -> o.jwt(j -> j.decoder(machineTokens)))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // the session is never read here: a browser's cookie counts for nothing on a machine route
                .securityContext(c -> c.securityContextRepository(new RequestAttributeSecurityContextRepository()))
                .requestCache(r -> r.disable())
                .csrf(c -> c.disable()); // no cookie is ever honoured here, so there is nothing to forge
        return http.build();
    }

    @Bean
    @Order(3)
    SecurityFilterChain browser(HttpSecurity http) throws Exception {
        http.securityMatcher(BROWSER)
                .addFilterBefore(new RefuseBearer(), SecurityContextHolderFilter.class)
                .authorizeHttpRequests(a -> a.anyRequest().hasRole("PERSON"))
                .csrf(c -> c.spa())
                .requestCache(r -> r.disable())
                .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)));
        return http.build();
    }

    @Bean
    @Order(4)
    SecurityFilterChain everythingElse(HttpSecurity http) throws Exception {
        http.authorizeHttpRequests(a -> a
                        // only the container's forward of an error already decided elsewhere; a direct /error is denied
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .anyRequest().denyAll())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .securityContext(c -> c.securityContextRepository(new RequestAttributeSecurityContextRepository()))
                .requestCache(r -> r.disable())
                .csrf(c -> c.disable())
                .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)));
        return http.build();
    }

    @Bean
    JwtDecoder machineTokens() {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) TestKeys.ISSUER_KEYS.getPublic()).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(ISSUER),
                new MachineTokenOnly()));
        return decoder;
    }

    /** An access token for the API, never an ID token and never a token issued for the web client. */
    static final class MachineTokenOnly implements OAuth2TokenValidator<Jwt> {
        @Override
        public OAuth2TokenValidatorResult validate(Jwt jwt) {
            List<String> aud = jwt.getAudience() == null ? List.of() : jwt.getAudience();
            if (!aud.contains(MACHINE_AUDIENCE)) return refuse("not for the API");
            if (aud.contains(WEB_CLIENT_ID) || WEB_CLIENT_ID.equals(jwt.getClaimAsString("azp")))
                return refuse("issued for the web client");
            if (jwt.hasClaim("nonce") || jwt.hasClaim("at_hash") || jwt.hasClaim("c_hash"))
                return refuse("an ID token");
            return OAuth2TokenValidatorResult.success();
        }

        private static OAuth2TokenValidatorResult refuse(String why) {
            return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", why, null));
        }
    }

    /** A bearer token on a browser route is refused, whatever else the request carries. */
    static final class RefuseBearer extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            String authorization = request.getHeader("Authorization");
            if (authorization != null && authorization.regionMatches(true, 0, "Bearer", 0, 6)
                    || request.getParameter("access_token") != null) {
                response.sendError(HttpStatus.UNAUTHORIZED.value());
                return;
            }
            chain.doFilter(request, response);
        }
    }

    @RestController
    static class SignIn {
        private final HttpSessionSecurityContextRepository sessions = new HttpSessionSecurityContextRepository();

        /** Stand-in for the OIDC callback (proof 1): a new session ID holding only the security context. */
        @GetMapping("/sign-in/test-callback")
        void callback(@RequestParam("person") String person, HttpServletRequest request, HttpServletResponse response) {
            if (request.getSession(false) != null) request.changeSessionId();
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(person, null,
                    List.of(new SimpleGrantedAuthority("ROLE_PERSON"))));
            request.getSession(true);
            sessions.saveContext(context, request, response);
            response.setStatus(204);
        }
    }

    @RestController
    static class Browser {
        @GetMapping("/api/cases")
        String cases(Authentication who) {
            return "cases for " + who.getName();
        }

        @PostMapping("/api/cases")
        String create(Authentication who) {
            return "created by " + who.getName();
        }

        @GetMapping("/app/home")
        String home() {
            return "home";
        }
    }

    @RestController
    static class Machine {
        @GetMapping("/api/machine/status")
        String status(Authentication who) {
            return "machine " + who.getName();
        }

        @PostMapping("/api/machine/intake")
        String intake(Authentication who) {
            return "taken from " + who.getName();
        }
    }

    /** A route added outside every prefix: denied by default, by chain 4. */
    @RestController
    static class Forgotten {
        @GetMapping("/internal/debug")
        String debug() {
            return "should never be reached";
        }
    }
}
