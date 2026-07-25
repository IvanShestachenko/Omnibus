package cz.cvut.ear.bus2holiday.security;

import io.jsonwebtoken.Jwts;

import jakarta.annotation.PostConstruct;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Component;

import java.security.interfaces.RSAPrivateKey;
import java.util.Date;
import java.util.stream.Collectors;

/**
 * Signs session JWTs with RS256 using the Auth &amp; Identity Module's RSA private key.
 *
 * <p>This is the only component that ever touches the private key; every other module verifies
 * signatures with {@link JwtVerifier} instead, using the public key only.
 */
@Component
public class JwtIssuer {

    @Value("${jwt.private-key}")
    private Resource privateKeyResource;

    @Value("${jwt.expiration}")
    private long jwtExpiration;

    private RSAPrivateKey privateKey;

    @PostConstruct
    void init() throws Exception {
        privateKey = PemUtils.readPrivateKey(privateKeyResource);
    }

    public String generateToken(Authentication authentication, Long userId) {
        String roles =
                authentication.getAuthorities().stream()
                        .map(GrantedAuthority::getAuthority)
                        .collect(Collectors.joining(","));

        Date now = new Date();
        return Jwts.builder()
                .subject(authentication.getName())
                .claim("userId", userId)
                .claim("roles", roles)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + jwtExpiration))
                .signWith(privateKey, Jwts.SIG.RS256)
                .compact();
    }
}
