package cz.cvut.ear.bus2holiday.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/** Authenticates the future Payment Service without mixing service and user JWT semantics. */
@Component
public class InternalSystemAuthenticationFilter extends OncePerRequestFilter {

    public static final String INTERNAL_PATH_PREFIX = "/api/booking/internal/";

    private static final String BEARER_PREFIX = "Bearer ";
    private static final int MINIMUM_TOKEN_LENGTH = 32;

    private final byte[] configuredToken;

    public InternalSystemAuthenticationFilter(
            @Value("${app.internal-auth.token:}") String configuredToken) {
        if (!StringUtils.hasText(configuredToken)) {
            this.configuredToken = null;
            return;
        }
        if (configuredToken.length() < MINIMUM_TOKEN_LENGTH) {
            throw new IllegalArgumentException(
                    "Internal system token must contain at least 32 characters");
        }
        this.configuredToken = configuredToken.getBytes(StandardCharsets.UTF_8);
    }

    public static boolean isInternalRequest(HttpServletRequest request) {
        String requestUri = request.getRequestURI();
        String contextPath = request.getContextPath();
        String path =
                requestUri.startsWith(contextPath)
                        ? requestUri.substring(contextPath.length())
                        : requestUri;
        return path.startsWith(INTERNAL_PATH_PREFIX);
    }

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        return !isInternalRequest(request);
    }

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain)
            throws ServletException, IOException {
        String providedToken = bearerToken(request);
        if (!matchesConfiguredToken(providedToken)) {
            SecurityContextHolder.clearContext();
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }

        List<SimpleGrantedAuthority> authorities =
                List.of(new SimpleGrantedAuthority("ROLE_SYSTEM"));
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken("payment-service", null, authorities);
        authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
        SecurityContextHolder.getContext().setAuthentication(authentication);

        filterChain.doFilter(request, response);
    }

    private boolean matchesConfiguredToken(String providedToken) {
        if (configuredToken == null || !StringUtils.hasText(providedToken)) {
            return false;
        }
        return MessageDigest.isEqual(
                configuredToken, providedToken.getBytes(StandardCharsets.UTF_8));
    }

    private String bearerToken(HttpServletRequest request) {
        String authorization = request.getHeader("Authorization");
        if (!StringUtils.hasText(authorization) || !authorization.startsWith(BEARER_PREFIX)) {
            return null;
        }
        return authorization.substring(BEARER_PREFIX.length());
    }
}
