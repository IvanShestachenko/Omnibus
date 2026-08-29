package cz.cvut.ear.bus2holiday.config;

import cz.cvut.ear.bus2holiday.observability.ControllerAuditInterceptor;

import org.springframework.context.annotation.Configuration;
import org.springframework.lang.NonNull;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Registers Spring MVC interceptors. */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final ControllerAuditInterceptor controllerAuditInterceptor;

    public WebMvcConfig(ControllerAuditInterceptor controllerAuditInterceptor) {
        this.controllerAuditInterceptor = controllerAuditInterceptor;
    }

    @Override
    public void addInterceptors(@NonNull InterceptorRegistry registry) {
        // Scoped to the API surface: actuator probes run on a fixed schedule and would otherwise
        // dominate the log without carrying information about application traffic.
        registry.addInterceptor(controllerAuditInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns("/actuator/**");
    }
}
