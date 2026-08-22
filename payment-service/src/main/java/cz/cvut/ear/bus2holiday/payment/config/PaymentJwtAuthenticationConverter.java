package cz.cvut.ear.bus2holiday.payment.config;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Arrays;
import java.util.List;

/** Reads the comma-separated roles claim emitted by the existing Auth module. */
@Component
public class PaymentJwtAuthenticationConverter
        implements Converter<Jwt, AbstractAuthenticationToken> {

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        String roles = jwt.getClaimAsString("roles");
        List<GrantedAuthority> authorities =
                !StringUtils.hasText(roles)
                        ? List.of()
                        : Arrays.stream(roles.split(","))
                                .map(String::trim)
                                .filter(StringUtils::hasText)
                                .<GrantedAuthority>map(SimpleGrantedAuthority::new)
                                .toList();
        return new JwtAuthenticationToken(jwt, authorities, jwt.getSubject());
    }
}
