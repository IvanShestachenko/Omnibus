package cz.cvut.ear.bus2holiday.gateway.ratelimit;

import java.time.Instant;

/** Storage boundary kept independent of HTTP so Redis can replace the local implementation. */
public interface ClientRateLimiter {

    RateLimitDecision tryAcquire(String clientKey);

    record RateLimitDecision(
            boolean allowed,
            boolean firstRejection,
            int limit,
            int remaining,
            Instant resetAt) {}
}
