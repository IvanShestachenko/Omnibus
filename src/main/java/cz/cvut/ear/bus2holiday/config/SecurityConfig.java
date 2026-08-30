package cz.cvut.ear.bus2holiday.config;

import cz.cvut.ear.bus2holiday.security.InternalSystemAuthenticationFilter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.expression.method.DefaultMethodSecurityExpressionHandler;
import org.springframework.security.access.expression.method.MethodSecurityExpressionHandler;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

/**
 * Web security for the Core Backend: stateless JWT authentication and the public/private split.
 *
 * <h2>Why stateless</h2>
 *
 * No session is created ({@code SessionCreationPolicy.STATELESS}) and CSRF protection is disabled.
 * Both follow from the same fact: authentication is a bearer token the client sends explicitly, not
 * a cookie the browser attaches automatically. CSRF exists to stop a third-party page from riding
 * an ambient cookie; with no cookie there is nothing to ride, and a CSRF token would only add
 * ceremony. Statelessness is also what lets the HPA add and remove replicas freely — no replica
 * holds session state another one would need.
 *
 * <p>An unauthenticated request gets 401 from {@code HttpStatusEntryPoint} rather than a redirect
 * to a login form: this serves an API, and a 302 to HTML would be useless to a JSON client.
 *
 * <h2>What is public</h2>
 *
 * Trip search, individual trips, seat availability, routes, and terminals are open, because a
 * visitor has to be able to browse and price a journey before deciding to register. Everything
 * else defaults to authenticated via {@code anyRequest().authenticated()} — the allowlist is
 * explicit, so a newly added endpoint is closed until someone deliberately opens it.
 *
 * <h2>Two authentication filters</h2>
 *
 * {@link cz.cvut.ear.bus2holiday.security.InternalSystemAuthenticationFilter} runs first and only
 * looks at {@code /api/booking/internal/**}, where the Payment Service authenticates with a shared
 * service token and receives {@code ROLE_SYSTEM}. {@link JwtAuthenticationFilter} then handles
 * ordinary user tokens. Keeping service-to-service credentials on a separate path and a separate
 * role means an internal endpoint can never be reached with a user's JWT, however privileged that
 * user is.
 *
 * <p>Role checks themselves live on the controllers as {@code @PreAuthorize}, enabled by
 * {@code @EnableMethodSecurity}, rather than as URL patterns here — an endpoint carries its own
 * authorisation, so moving or renaming it cannot silently detach the rule.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@Profile("!test")
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final InternalSystemAuthenticationFilter internalSystemAuthenticationFilter;
    private final List<String> allowedOriginPatterns;

    public SecurityConfig(
            JwtAuthenticationFilter jwtAuthenticationFilter,
            InternalSystemAuthenticationFilter internalSystemAuthenticationFilter,
            @Value("${app.cors.allowed-origin-patterns}") List<String> allowedOriginPatterns) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
        this.internalSystemAuthenticationFilter = internalSystemAuthenticationFilter;
        this.allowedOriginPatterns = allowedOriginPatterns;
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration configuration)
            throws Exception {
        return configuration.getAuthenticationManager();
    }

    /**
     * SUPER_ADMIN inherits every ADMIN authority, so existing {@code hasRole('ROLE_ADMIN')}
     * checks keep working unchanged for super-admins.
     */
    @Bean
    static RoleHierarchy roleHierarchy() {
        return RoleHierarchyImpl.fromHierarchy("ROLE_SUPER_ADMIN > ROLE_ADMIN");
    }

    // Must be static, and defined alongside @EnableMethodSecurity, so the hierarchy is wired
    // in before method-security proxies are created (see Spring Security RoleHierarchy docs).
    @Bean
    static MethodSecurityExpressionHandler methodSecurityExpressionHandler(
            RoleHierarchy roleHierarchy) {
        DefaultMethodSecurityExpressionHandler handler =
                new DefaultMethodSecurityExpressionHandler();
        handler.setRoleHierarchy(roleHierarchy);
        return handler;
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowCredentials(true);
        config.setAllowedOriginPatterns(allowedOriginPatterns);
        config.setAllowedMethods(
                Arrays.asList("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "HEAD"));
        config.setAllowedHeaders(List.of("*"));
        config.setExposedHeaders(Arrays.asList("Authorization", "Location", "Content-Type"));
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http.cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .csrf(AbstractHttpConfigurer::disable)
                .exceptionHandling(
                        ehc ->
                                ehc.authenticationEntryPoint(
                                        new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .sessionManagement(
                        sess -> sess.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(
                        auth ->
                                auth.requestMatchers("/api/booking/internal/**")
                                        .hasAuthority("ROLE_SYSTEM")
                                        .requestMatchers("/actuator/health/**")
                                        .permitAll()
                                        .requestMatchers("/api/auth/**")
                                        .permitAll()
                                        .requestMatchers("/api/trips/search")
                                        .permitAll()
                                        .requestMatchers("/api/trips/{id}")
                                        .permitAll()
                                        .requestMatchers("/api/trips/{id}/available-seats")
                                        .permitAll()
                                        .requestMatchers("/api/routes/**")
                                        .permitAll()
                                        .requestMatchers("/api/terminals/**")
                                        .permitAll()
                                        .requestMatchers("/error")
                                        .permitAll()
                                        .anyRequest()
                                        .authenticated())
                .headers(
                        customizer ->
                                customizer.frameOptions(
                                        HeadersConfigurer.FrameOptionsConfig::sameOrigin))
                .addFilterBefore(
                        internalSystemAuthenticationFilter,
                        UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(
                        jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
