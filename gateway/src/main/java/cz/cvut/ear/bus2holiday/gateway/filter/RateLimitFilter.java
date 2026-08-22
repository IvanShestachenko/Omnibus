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
