package cz.cvut.ear.bus2holiday.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public final class BackendAccessLogFilter extends OncePerRequestFilter {

    public static final String TRACE_ID_HEADER = "X-Trace-Id";
    public static final String TRACE_ID_MDC_KEY = "trace.id";

    private static final Logger LOG = LoggerFactory.getLogger(BackendAccessLogFilter.class);

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        String path = pathWithinApplication(request);
        return !path.equals("/api") && !path.startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain)
            throws ServletException, IOException {
        String traceId = resolveTraceId(request.getHeader(TRACE_ID_HEADER));
        String previousTraceId = MDC.get(TRACE_ID_MDC_KEY);
        long startedAt = System.nanoTime();
        boolean chainCompleted = false;

        MDC.put(TRACE_ID_MDC_KEY, traceId);
        response.setHeader(TRACE_ID_HEADER, traceId);

        try {
            filterChain.doFilter(request, response);
            chainCompleted = true;
        } finally {
            int responseStatus = response.getStatus();
            int loggedStatus = chainCompleted || responseStatus >= 400 ? responseStatus : 500;
            long duration = System.nanoTime() - startedAt;

            try {
                LOG.atInfo()
                        .addKeyValue("event.action", "http_request")
                        .addKeyValue("http.request.method", request.getMethod())
                        .addKeyValue("url.path", request.getRequestURI())
                        .addKeyValue("http.response.status_code", loggedStatus)
                        .addKeyValue("event.duration", duration)
                        .addKeyValue("event.outcome", loggedStatus < 400 ? "success" : "failure")
                        .log("HTTP request completed");
            } finally {
                restoreTraceId(previousTraceId);
            }
        }
    }

    private String resolveTraceId(String candidate) {
        if (candidate != null) {
            try {
                UUID parsed = UUID.fromString(candidate);
                String canonicalTraceId = parsed.toString();
                if (candidate.length() == canonicalTraceId.length()
                        && canonicalTraceId.equalsIgnoreCase(candidate)) {
                    return canonicalTraceId;
                }
            } catch (IllegalArgumentException ignored) {
                // Invalid external trace IDs are replaced instead of being propagated.
            }
        }
        return UUID.randomUUID().toString();
    }

    private String pathWithinApplication(HttpServletRequest request) {
        String requestUri = request.getRequestURI();
        String contextPath = request.getContextPath();
        return requestUri.startsWith(contextPath)
                ? requestUri.substring(contextPath.length())
                : requestUri;
    }

    private void restoreTraceId(String previousTraceId) {
        if (previousTraceId == null) {
            MDC.remove(TRACE_ID_MDC_KEY);
            return;
        }
        MDC.put(TRACE_ID_MDC_KEY, previousTraceId);
    }
}
