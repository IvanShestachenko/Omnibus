package cz.cvut.ear.bus2holiday.gateway.filter;

import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;

@Component
public final class AccessLogFilter implements WebFilter, Ordered {

    private static final Logger LOG = LoggerFactory.getLogger(AccessLogFilter.class);
    private static final int CLIENT_CLOSED_REQUEST_STATUS = 499;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (!isApiRequest(exchange)) {
            return chain.filter(exchange);
        }

        long startedAt = System.nanoTime();
        String method = exchange.getRequest().getMethod().name();
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        String traceId = exchange.getAttributeOrDefault(
                TraceIdFilter.TRACE_ID_ATTRIBUTE, "unknown");
        AtomicBoolean logged = new AtomicBoolean();

        exchange.getResponse().beforeCommit(() -> Mono.fromRunnable(() -> logOnce(
                exchange, logged, traceId, method, path, startedAt, null)));

        return chain.filter(exchange).doFinally(signalType -> {
            if (signalType == SignalType.ON_COMPLETE || signalType == SignalType.CANCEL) {
                logOnce(exchange, logged, traceId, method, path, startedAt, signalType);
            }
        });
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 12;
    }

    private boolean isApiRequest(ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        return path.equals("/api") || path.startsWith("/api/");
    }

    private void logOnce(
            ServerWebExchange exchange,
            AtomicBoolean logged,
            String traceId,
            String method,
            String path,
            long startedAt,
            SignalType terminalSignal) {
        if (!logged.compareAndSet(false, true)) {
            return;
        }

        int statusCode = resolveStatusCode(exchange, terminalSignal);
        LOG.atInfo()
                .addKeyValue("event.action", "http_request")
                .addKeyValue("trace.id", traceId)
                .addKeyValue("http.request.method", method)
                .addKeyValue("url.path", path)
                .addKeyValue("http.response.status_code", statusCode)
                .addKeyValue("event.duration", System.nanoTime() - startedAt)
                .addKeyValue("event.outcome", statusCode < 400 ? "success" : "failure")
                .log("Gateway request completed");
    }

    private int resolveStatusCode(ServerWebExchange exchange, SignalType terminalSignal) {
        HttpStatusCode statusCode = exchange.getResponse().getStatusCode();
        if (statusCode != null) {
            return statusCode.value();
        }
        if (terminalSignal == SignalType.CANCEL) {
            return CLIENT_CLOSED_REQUEST_STATUS;
        }
        return 200;
    }
}
