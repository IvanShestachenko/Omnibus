package cz.cvut.ear.bus2holiday.gateway.ratelimit;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Bounded, per-process implementation intended for a single Gateway replica. */
@Component
public final class InMemoryFixedWindowRateLimiter implements ClientRateLimiter {

    private final Cache<String, Window> windows;
    private final int limit;
    private final Duration windowLength;
    private final Clock clock;

    @Autowired
    public InMemoryFixedWindowRateLimiter(
            @Value("${gateway.rate-limit.requests-per-window}") int limit,
            @Value("${gateway.rate-limit.window}") Duration windowLength,
            @Value("${gateway.rate-limit.max-clients}") long maxClients) {
        this(limit, windowLength, maxClients, Clock.systemUTC());
    }

    InMemoryFixedWindowRateLimiter(
            int limit, Duration windowLength, long maxClients, Clock clock) {
        if (limit < 1) {
            throw new IllegalArgumentException("Rate limit must be positive");
        }
        if (windowLength.isZero() || windowLength.isNegative()) {
            throw new IllegalArgumentException("Rate limit window must be positive");
        }
        if (maxClients < 1) {
            throw new IllegalArgumentException("Maximum number of clients must be positive");
        }

        this.limit = limit;
        this.windowLength = windowLength;
        this.clock = clock;
        this.windows = Caffeine.newBuilder()
                .maximumSize(maxClients)
                .expireAfterWrite(windowLength)
                .build();
    }

    @Override
    public RateLimitDecision tryAcquire(String clientKey) {
        Window window = windows.get(
                clientKey, ignored -> new Window(clock.instant().plus(windowLength)));
        return window.acquire(limit);
    }

    private static final class Window {

        private final Instant resetAt;
        private final AtomicInteger acceptedRequests = new AtomicInteger();
        private final AtomicBoolean rejectionReported = new AtomicBoolean();

        private Window(Instant resetAt) {
            this.resetAt = resetAt;
        }

        private RateLimitDecision acquire(int limit) {
            int previouslyAccepted = acceptedRequests.getAndUpdate(
                    current -> current < limit ? current + 1 : current);
            boolean allowed = previouslyAccepted < limit;
            int remaining = allowed ? limit - previouslyAccepted - 1 : 0;
            boolean firstRejection =
                    !allowed && rejectionReported.compareAndSet(false, true);

            return new RateLimitDecision(
                    allowed, firstRejection, limit, remaining, resetAt);
        }
    }
}
