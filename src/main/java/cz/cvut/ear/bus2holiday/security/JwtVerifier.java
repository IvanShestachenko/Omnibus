package cz.cvut.ear.bus2holiday.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;

import jakarta.annotation.PostConstruct;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.security.interfaces.RSAPublicKey;

/**
 * Verifies RS256 session JWTs using only the Auth &amp; Identity Module's public key.
 *
 * <p>No database lookup or call back to the Auth module is required, which is what lets
 * peripheral modules (and, per the design, the Payment service) validate tokens purely in-memory.
 */
@Component
public class JwtVerifier {

    @Value("${jwt.public-key}")
    private Resource publicKeyResource;

    private RSAPublicKey publicKey;

    @PostConstruct
    void init() throws Exception {
        publicKey = PemUtils.readPublicKey(publicKeyResource);
    }

    public Claims parseClaims(String token) {
        return Jwts.parser().verifyWith(publicKey).build().parseSignedClaims(token).getPayload();
    }

    public boolean validateToken(String token) {
        try {
            parseClaims(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            return false;
        }
    }
}
