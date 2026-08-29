package cz.cvut.ear.bus2holiday.observability;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Records which controller method served a request.
 *
 * <p>This deliberately does not replace {@link BackendAccessLogFilter}. A servlet filter runs
 * before Spring MVC has resolved a handler, so it can only report the raw URL; by the time an
 * interceptor runs, the {@link HandlerMethod} is known. That distinction is the reason this is an
 * interceptor: it attributes traffic to the code that handled it — {@code UserController#getMe}
 * rather than {@code /api/users/me} — which is what makes per-endpoint latency and error rates
 * groupable once the URL contains identifiers.
 *
 * <p>Entries join the surrounding access log through the {@code trace.id} the filter puts in the
 * MDC, so both lines describe one request.
 */
@Component
public class ControllerAuditInterceptor implements HandlerInterceptor {

    private static final Logger LOG = LoggerFactory.getLogger(ControllerAuditInterceptor.class);

    private static final String START_TIME_ATTRIBUTE =
            ControllerAuditInterceptor.class.getName() + ".startedAt";

    @Override
    public boolean preHandle(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull Object handler) {
        request.setAttribute(START_TIME_ATTRIBUTE, System.nanoTime());
        return true;
    }

    @Override
    public void afterCompletion(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull Object handler,
            @Nullable Exception ex) {
        // Unmatched paths are served by the static resource handler, not a controller. Those are
        // already reported by the access log filter and carry no handler worth attributing.
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return;
        }

        Object startedAt = request.getAttribute(START_TIME_ATTRIBUTE);
        long duration = startedAt instanceof Long start ? System.nanoTime() - start : -1L;
        int status = response.getStatus();

        LOG.atInfo()
                .addKeyValue("event.action", "controller_invocation")
                .addKeyValue("http.request.method", request.getMethod())
                .addKeyValue(
                        "code.namespace", handlerMethod.getBeanType().getSimpleName())
                .addKeyValue("code.function", handlerMethod.getMethod().getName())
                .addKeyValue("http.response.status_code", status)
                .addKeyValue("event.duration", duration)
                .addKeyValue("event.outcome", ex == null && status < 400 ? "success" : "failure")
                .log("Controller handled request");
    }
}
