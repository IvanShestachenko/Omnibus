package cz.cvut.ear.bus2holiday.gateway.config;

import static org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers.pathMatchers;

import java.io.IOException;
import java.io.InputStream;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.security.web.server.util.matcher.OrServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;

/**
 * Authentication at the edge: three ordered filter chains, one per class of traffic.
 *
 * <p>Verification happens here rather than in each service, so a request that reaches Core or the
 * Payment Service has already had its token checked. The Gateway holds only the RSA <em>public</em>
 * key — it can verify a signature but cannot produce one. Only Core, which issues tokens, has the
 * private key, so compromising the Gateway does not let an attacker mint credentials.
 *
 * <h2>The chains, in order</h2>
 *
 * <ol>
 *   <li><b>{@code /api/booking/internal/**} — {@code denyAll}.</b> These endpoints exist for
 *       service-to-service calls authenticated by a shared token, and services reach each other
 *       directly over the cluster network. Refusing them at the edge means the internal API has no
 *       route in from the internet at all, rather than relying on the token alone to hold the line.
 *   <li><b>Public endpoints — {@code permitAll}, and deliberately no resource server.</b> A visitor
 *       must be able to search trips before registering. Omitting the resource server matters: with
 *       it installed, a stale or malformed {@code Authorization} header left over from an expired
 *       session would fail browsing that needs no authentication at all. The Stripe webhook is
 *       public here too: Stripe cannot hold a JWT, so the Payment Service authenticates it by its
 *       {@code Stripe-Signature} instead.
 *   <li><b>Everything else under {@code /api/**} — authenticated.</b> The catch-all is closed, so a
 *       new endpoint is protected until someone deliberately adds it to the public list.
 * </ol>
 *
 * <h2>Token validation</h2>
 *
 * RS256 is pinned as the only accepted algorithm, which closes the algorithm-substitution attack
 * where a token arrives claiming a different (or absent) signature scheme. An {@code exp} claim is
 * required — a token without one would otherwise validate forever — and
 * {@link org.springframework.security.oauth2.jwt.JwtTimestampValidator} runs with zero clock skew,
 * since issuer and verifier are containers sharing one host clock and no leeway is warranted.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebFluxSecurity
public class GatewaySecurityConfig {

    private static final String[] PUBLIC_READ_PATHS = {
        "/api/trips/search",
        "/api/trips/{id:[0-9]+}",
        "/api/trips/{id:[0-9]+}/available-seats",
        "/api/routes",
        "/api/routes/popular",
        "/api/routes/{id:[0-9]+}",
        "/api/terminals"
    };

    // Exact path, so nothing else under /api/payments becomes reachable without a token.
    private static final String STRIPE_WEBHOOK_PATH = "/api/payments/webhooks/stripe";

    @Bean
    ReactiveJwtDecoder jwtDecoder(
            @Value("${spring.security.oauth2.resourceserver.jwt.public-key-location}")
                    Resource publicKeyResource)
            throws IOException {
        RSAPublicKey publicKey;
        try (InputStream input = publicKeyResource.getInputStream()) {
            publicKey = Objects.requireNonNull(
                    RsaKeyConverters.x509().convert(input), "JWT public key is invalid");
        }

        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withPublicKey(publicKey)
                .signatureAlgorithm(SignatureAlgorithm.RS256)
                .build();
        OAuth2TokenValidator<Jwt> expirationRequired =
                new JwtClaimValidator<Instant>("exp", Objects::nonNull);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                expirationRequired, new JwtTimestampValidator(Duration.ZERO)));
        return decoder;
    }

    @Bean
    @Order(-1)
    SecurityWebFilterChain internalEndpointsSecurity(ServerHttpSecurity http) {
        return stateless(http)
                .securityMatcher(pathMatchers("/api/booking/internal/**"))
                .authorizeExchange(exchanges -> exchanges.anyExchange().denyAll())
                .build();
    }

    @Bean
    @Order(0)
    SecurityWebFilterChain publicEndpointsSecurity(ServerHttpSecurity http) {
        // Do not install the resource server here: public endpoints ignore malformed Bearer tokens.
        return stateless(http)
                .securityMatcher(publicEndpoints())
                .authorizeExchange(exchanges -> exchanges.anyExchange().permitAll())
                .build();
    }

    @Bean
    @Order(1)
    SecurityWebFilterChain protectedApiSecurity(
            ServerHttpSecurity http, ReactiveJwtDecoder jwtDecoder) {
        return stateless(http)
                .securityMatcher(pathMatchers("/api/**"))
                .authorizeExchange(exchanges -> exchanges.anyExchange().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> jwt.jwtDecoder(jwtDecoder)))
                .build();
    }

    @Bean
    @Order(2)
    SecurityWebFilterChain fallbackSecurity(ServerHttpSecurity http) {
        return stateless(http)
                .authorizeExchange(exchanges -> exchanges
                        .pathMatchers(
                                HttpMethod.GET,
                                "/actuator/health",
                                "/actuator/health/**")
                        .permitAll()
                        .pathMatchers(
                                HttpMethod.HEAD,
                                "/actuator/health",
                                "/actuator/health/**")
                        .permitAll()
                        .anyExchange()
                        .denyAll())
                .build();
    }

    private ServerHttpSecurity stateless(ServerHttpSecurity http) {
        return http.csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .logout(ServerHttpSecurity.LogoutSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance());
    }

    private ServerWebExchangeMatcher publicEndpoints() {
        return new OrServerWebExchangeMatcher(
                pathMatchers(HttpMethod.OPTIONS, "/api/**"),
                pathMatchers(
                        HttpMethod.POST,
                        "/api/auth/login",
                        "/api/auth/register",
                        STRIPE_WEBHOOK_PATH),
                pathMatchers(HttpMethod.GET, PUBLIC_READ_PATHS),
                pathMatchers(HttpMethod.HEAD, PUBLIC_READ_PATHS));
    }
}
