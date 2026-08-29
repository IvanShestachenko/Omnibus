package cz.cvut.ear.bus2holiday.gateway.filter;

import cz.cvut.ear.bus2holiday.gateway.ratelimit.ClientRateLimiter;
import cz.cvut.ear.bus2holiday.gateway.ratelimit.ClientRateLimiter.RateLimitDecision;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.support.ipresolver.RemoteAddressResolver;
import org.springframework.cloud.gateway.support.ipresolver.XForwardedRemoteAddressResolver;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

@Component
/**
 * Per-client request throttling at the edge.
 *
 * <p>Placed on the Gateway rather than in Core so that abusive traffic is rejected before it can
 * consume a database connection or a Core worker thread — the resources actually worth protecting
 * are behind this point.
 *
 * <h2>Determining the client</h2>
 *
 * The client is identified by IP, and how that IP is read depends on deployment. Behind a reverse
 * proxy the socket address is the proxy's, so every request would land in one bucket and a single
 * caller could exhaust the limit for everyone. Read directly from an untrusted network, however,
 * {@code X-Forwarded-For} is caller-supplied and trusting it would let anyone bypass the limit by
 * forging a header.
 *
 * <p>Neither default is safe everywhere, so the number of trusted proxy hops is configuration:
 * {@code trusted-proxy-hops = 0} uses the socket address, and a positive value takes the
 * corresponding entry from {@code X-Forwarded-For}. The value must match the real topology — behind
 * the Caddy reverse proxy it is 1.
 *
 * <p>Only {@code /api} traffic is counted; CORS preflight requests are exempt, because a browser
 * issues them on the application's behalf and rejecting one would fail the real request that
 * follows without the client having sent anything abusive.
 *
 * <p>Responses always carry {@code X-RateLimit-*} headers, and a rejection adds
 * {@code Retry-After}, so a client can back off deliberately instead of guessing.
 *
 * <p>Counting is delegated to {@link ClientRateLimiter} — a <b>Strategy</b>, so the accounting can
 * change without touching request handling. The shipped
 * {@link cz.cvut.ear.bus2holiday.gateway.ratelimit.InMemoryFixedWindowRateLimiter} keeps fixed
 * windows in a bounded Caffeine cache, which makes the limit per-instance. That is accurate enough
 * as protection while keeping the decision local: a shared counter in Redis would put a network
 * round trip, and another way to fail, in front of every request.
 */
public final class RateLimitFilter implements WebFilter, Ordered {

    public static final String LIMIT_HEADER = "X-RateLimit-Limit";
    public static final String REMAINING_HEADER = "X-RateLimit-Remaining";
    public static final String RESET_HEADER = "X-RateLimit-Reset";

    private static final Logger LOG = LoggerFactory.getLogger(RateLimitFilter.class);
    private static final RemoteAddressResolver DIRECT_CLIENT_ADDRESS_RESOLVER =
            new RemoteAddressResolver() {
                @Override
                public InetSocketAddress resolve(ServerWebExchange exchange) {
                    return exchange.getRequest().getRemoteAddress();
                }
            };

    private final ClientRateLimiter rateLimiter;
    private final boolean enabled;
    private final RemoteAddressResolver clientAddressResolver;

    public RateLimitFilter(
            ClientRateLimiter rateLimiter,
            @Value("${gateway.rate-limit.enabled}") boolean enabled,
            @Value("${gateway.rate-limit.trusted-proxy-hops}") int trustedProxyHops) {
        if (trustedProxyHops < 0) {
            throw new IllegalArgumentException("Trusted proxy hops cannot be negative");
        }

        this.rateLimiter = rateLimiter;
        this.enabled = enabled;
        this.clientAddressResolver = trustedProxyHops == 0
                ? DIRECT_CLIENT_ADDRESS_RESOLVER
                : XForwardedRemoteAddressResolver.maxTrustedIndex(trustedProxyHops);
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (!enabled || !isApiRequest(exchange) || isOptionsRequest(exchange)) {
            return chain.filter(exchange);
        }

        String clientKey = resolveClientKey(exchange);
        RateLimitDecision decision = rateLimiter.tryAcquire(clientKey);

        if (decision.allowed()) {
            exchange.getResponse().beforeCommit(() -> Mono.fromRunnable(
                    () -> applyRateLimitHeaders(exchange.getResponse(), decision)));
            return chain.filter(exchange);
        }

        String traceId = exchange.getAttributeOrDefault(
                TraceIdFilter.TRACE_ID_ATTRIBUTE, "unknown");
        if (decision.firstRejection()) {
            LOG.atWarn()
                    .addKeyValue("event.action", "rate_limit_rejected")
                    .addKeyValue("trace.id", traceId)
                    .addKeyValue("rate_limit.limit", decision.limit())
                    .addKeyValue("rate_limit.reset_at", decision.resetAt().toString())
                    .log("Gateway rate limit reached");
        }

        return writeRejection(exchange, decision, traceId);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 20;
    }

    private boolean isApiRequest(ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        return path.equals("/api") || path.startsWith("/api/");
    }

    private boolean isOptionsRequest(ServerWebExchange exchange) {
        return exchange.getRequest().getMethod() == HttpMethod.OPTIONS;
    }

    private String resolveClientKey(ServerWebExchange exchange) {
        InetSocketAddress remoteAddress = clientAddressResolver.resolve(exchange);
        if (remoteAddress == null) {
            return "unknown";
        }

        InetAddress address = remoteAddress.getAddress();
        return address == null ? remoteAddress.getHostString() : address.getHostAddress();
    }

    private Mono<Void> writeRejection(
            ServerWebExchange exchange, RateLimitDecision decision, String traceId) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        applyRateLimitHeaders(response, decision);
        response.getHeaders().set(
                "Retry-After", Long.toString(retryAfterSeconds(decision.resetAt())));

        byte[] body = ("{\"status\":429,\"error\":\"Too Many Requests\",\"traceId\":\""
                        + traceId
                        + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
    }

    private void applyRateLimitHeaders(
            ServerHttpResponse response, RateLimitDecision decision) {
        response.getHeaders().set(LIMIT_HEADER, Integer.toString(decision.limit()));
        response.getHeaders().set(
                REMAINING_HEADER, Integer.toString(decision.remaining()));
        response.getHeaders().set(
                RESET_HEADER, Long.toString(decision.resetAt().getEpochSecond()));
    }

    private long retryAfterSeconds(Instant resetAt) {
        long millis = Math.max(0, Duration.between(Instant.now(), resetAt).toMillis());
        return Math.max(1, (millis + 999) / 1000);
    }
}
