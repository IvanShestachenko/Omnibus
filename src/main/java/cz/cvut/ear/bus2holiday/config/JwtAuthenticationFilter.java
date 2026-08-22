package cz.cvut.ear.bus2holiday.config;

import cz.cvut.ear.bus2holiday.model.Passenger;
import cz.cvut.ear.bus2holiday.model.User;
import cz.cvut.ear.bus2holiday.security.InternalSystemAuthenticationFilter;
import cz.cvut.ear.bus2holiday.security.JwtVerifier;
import cz.cvut.ear.bus2holiday.security.model.UserDetails;
import cz.cvut.ear.bus2holiday.security.revocation.AccountAccessDecisionService;

import io.jsonwebtoken.Claims;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

/**
 * Authenticates requests from verified JWT claims after consulting the local account-revocation
 * projection. The projection uses PostgreSQL only while CDC is bootstrapping or degraded.
 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

    private final JwtVerifier jwtVerifier;
    private final AccountAccessDecisionService accountAccessDecisionService;

    public JwtAuthenticationFilter(
            JwtVerifier jwtVerifier,
            AccountAccessDecisionService accountAccessDecisionService) {
        this.jwtVerifier = jwtVerifier;
        this.accountAccessDecisionService = accountAccessDecisionService;
    }

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        return InternalSystemAuthenticationFilter.isInternalRequest(request);
    }

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain)
            throws ServletException, IOException {
        try {
            String jwt = getJwtFromRequest(request);

            if (StringUtils.hasText(jwt) && jwtVerifier.validateToken(jwt)) {
                Claims claims = jwtVerifier.parseClaims(jwt);
                Long userId = claims.get("userId", Long.class);

                if (accountAccessDecisionService.isAccountActive(userId)) {
                    // Detached stub, never persisted — concrete subtype is irrelevant since the
                    // authenticated roles come from the JWT's "roles" claim, not getRoleName().
                    User principal = new Passenger();
                    principal.setId(userId);
                    principal.setEmail(claims.getSubject());

                    List<GrantedAuthority> authorities = authoritiesFromClaims(claims);
                    UserDetails userDetails = new UserDetails(principal, authorities);
                    UsernamePasswordAuthenticationToken authentication =
                            new UsernamePasswordAuthenticationToken(
                                    userDetails, null, authorities);
                    authentication.setDetails(
                            new WebAuthenticationDetailsSource().buildDetails(request));

                    SecurityContextHolder.getContext().setAuthentication(authentication);
                }
            }
        } catch (Exception ex) {
            LOG.error("Could not set user authentication in security context", ex);
        }

        filterChain.doFilter(request, response);
    }

    private List<GrantedAuthority> authoritiesFromClaims(Claims claims) {
        String roles = claims.get("roles", String.class);
        if (!StringUtils.hasText(roles)) {
            return List.of();
        }
        return Arrays.stream(roles.split(","))
                .filter(StringUtils::hasText)
                .<GrantedAuthority>map(SimpleGrantedAuthority::new)
                .toList();
    }

    private String getJwtFromRequest(HttpServletRequest request) {
        String bearerToken = request.getHeader("Authorization");
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        return null;
    }
}
