package cz.cvut.ear.bus2holiday.security;

import cz.cvut.ear.bus2holiday.exception.UnauthorizedException;
import cz.cvut.ear.bus2holiday.security.model.UserDetails;

import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class SecurityUtils {

    private final RoleHierarchy roleHierarchy;

    public SecurityUtils(RoleHierarchy roleHierarchy) {
        this.roleHierarchy = roleHierarchy;
    }

    public Long getCurrentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            throw new UnauthorizedException("Not authenticated");
        }

        UserDetails userDetails = (UserDetails) auth.getPrincipal();
        return userDetails.getUser().getId();
    }

    /**
     * Expands through {@link RoleHierarchy} (SUPER_ADMIN &gt; ADMIN) before matching, so this
     * agrees with {@code @PreAuthorize("hasRole(...)")} checks instead of comparing the raw JWT
     * authority string — otherwise a super-admin's token (which only ever carries the single
     * literal authority ROLE_SUPER_ADMIN) would fail a manual hasRole("ROLE_ADMIN") check here
     * even though the same check passes via @PreAuthorize elsewhere.
     */
    public boolean hasRole(String role) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return roleHierarchy.getReachableGrantedAuthorities(auth.getAuthorities()).stream()
                .anyMatch(a -> a.getAuthority().equals(role));
    }
}
