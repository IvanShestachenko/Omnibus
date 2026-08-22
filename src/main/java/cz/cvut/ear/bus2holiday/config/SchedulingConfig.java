package cz.cvut.ear.bus2holiday.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Enables maintenance jobs, which must remain safe to execute on every backend replica. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig {}
