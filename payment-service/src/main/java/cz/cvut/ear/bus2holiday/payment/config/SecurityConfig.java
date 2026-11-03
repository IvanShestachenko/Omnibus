package cz.cvut.ear.bus2holiday.payment.config;

import cz.cvut.ear.bus2holiday.payment.api.StripeWebhookController;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

import java.io.IOException;
import java.io.InputStream;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    @Bean
    NimbusJwtDecoder jwtDecoder(
            @Value("${spring.security.oauth2.resourceserver.jwt.public-key-location}")
                    Resource publicKeyResource)
            throws IOException {
        RSAPublicKey publicKey;
        try (InputStream input = publicKeyResource.getInputStream()) {
            publicKey =
                    Objects.requireNonNull(
                            RsaKeyConverters.x509().convert(input),
                            "JWT public key is invalid");
        }

        NimbusJwtDecoder decoder =
                NimbusJwtDecoder.withPublicKey(publicKey)
                        .signatureAlgorithm(SignatureAlgorithm.RS256)
                        .build();
        OAuth2TokenValidator<Jwt> expirationRequired =
                new JwtClaimValidator<Instant>("exp", Objects::nonNull);
        OAuth2TokenValidator<Jwt> positiveUserId =
                new JwtClaimValidator<Object>(
                        "userId",
                        claim -> claim instanceof Number number && number.longValue() > 0);
        decoder.setJwtValidator(
                new DelegatingOAuth2TokenValidator<>(
                        expirationRequired,
                        positiveUserId,
                        new JwtTimestampValidator(Duration.ZERO)));
        return decoder;
    }

    /**
     * Stripe cannot present a JWT; its requests are authenticated by {@code Stripe-Signature},
     * which {@link StripeWebhookController} verifies before reading the body. This chain has no
     * resource server, so an unrelated {@code Authorization} header cannot fail the request. It
     * matches {@code POST} only, as the Gateway does; any other method falls to the JWT chain.
     */
    @Bean
    @Order(0)
    SecurityFilterChain stripeWebhookSecurity(HttpSecurity http) throws Exception {
        return stateless(http)
                .securityMatcher(
                        PathPatternRequestMatcher.withDefaults()
                                .matcher(HttpMethod.POST, StripeWebhookController.PATH))
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .build();
    }

    @Bean
    @Order(1)
    SecurityFilterChain paymentSecurity(
            HttpSecurity http,
            NimbusJwtDecoder jwtDecoder,
            PaymentJwtAuthenticationConverter authenticationConverter)
            throws Exception {
        return stateless(http)
                .exceptionHandling(
                        errors ->
                                errors.authenticationEntryPoint(
                                        new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .authorizeHttpRequests(
                        requests ->
                                requests.requestMatchers("/actuator/health/**")
                                        .permitAll()
                                        .requestMatchers("/api/payments/**")
                                        .hasAuthority("ROLE_PASSENGER")
                                        .anyRequest()
                                        .denyAll())
                .oauth2ResourceServer(
                        oauth ->
                                oauth.jwt(
                                        jwt ->
                                                jwt.decoder(jwtDecoder)
                                                        .jwtAuthenticationConverter(
                                                                authenticationConverter)))
                .build();
    }

    private static HttpSecurity stateless(HttpSecurity http) throws Exception {
        return http.csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(
                        sessions ->
                                sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
    }
}
