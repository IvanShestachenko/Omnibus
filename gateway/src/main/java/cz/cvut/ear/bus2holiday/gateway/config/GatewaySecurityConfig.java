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
                pathMatchers(HttpMethod.POST, "/api/auth/login", "/api/auth/register"),
                pathMatchers(HttpMethod.GET, PUBLIC_READ_PATHS),
                pathMatchers(HttpMethod.HEAD, PUBLIC_READ_PATHS));
    }
}
