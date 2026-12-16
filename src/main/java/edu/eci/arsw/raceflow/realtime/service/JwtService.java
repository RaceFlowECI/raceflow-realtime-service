package edu.eci.arsw.raceflow.realtime.service;

import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

/**
 * Verifies JWTs issued by auth-service. Used both by the WebSocket handshake
 * interceptor and the REST controllers to authenticate requests, since
 * realtime-service trusts auth-service's tokens rather than issuing its own.
 */
@Service
public class JwtService {

    /** Claim that marks a service-to-service token; auth-service requires it on gRPC calls. */
    public static final String INTERNAL_SCOPE_CLAIM = "scope";
    /** Value of {@link #INTERNAL_SCOPE_CLAIM} for the internal gRPC API. */
    public static final String INTERNAL_GRPC_SCOPE = "internal-grpc";
    private static final long INTERNAL_TOKEN_TTL_MS = 60_000;

    private final SecretKey key;

    /**
     * @param secret the shared HMAC signing secret, same value configured in auth-service
     */
    public JwtService(@Value("${jwt.secret}") String secret) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * @param token a valid JWT
     * @return the email stored in the token's subject claim
     */
    public String extractEmail(String token) {
        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload()
                .getSubject();
    }

    /**
     * @param token the JWT to validate
     * @return true if the token's signature and expiration are valid
     */
    /**
     * Issues a short-lived token that authenticates this service to
     * auth-service's internal gRPC API.
     *
     * @return a compact JWT with {@code scope=internal-grpc}, valid for one minute
     */
    public String generateInternalToken() {
        Date now = new Date();
        return Jwts.builder()
                .subject("realtime-service")
                .claim(INTERNAL_SCOPE_CLAIM, INTERNAL_GRPC_SCOPE)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + INTERNAL_TOKEN_TTL_MS))
                .signWith(key, Jwts.SIG.HS256)
                .compact();
    }

    public boolean isTokenValid(String token) {
        try {
            Jwts.parser().verifyWith(key).build().parseSignedClaims(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            return false;
        }
    }
}
