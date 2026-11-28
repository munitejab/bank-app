package com.bank.app.config;

import io.micrometer.observation.ObservationPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;

@Configuration
public class ObservabilityConfig {

    /**
     * Health probes and metric scrapes fire constantly and say nothing about the product; tracing them would
     * bury real requests and burn the free-tier quota. Nothing under /actuator is observed.
     */
    @Bean
    ObservationPredicate skipActuatorNoise() {
        return (name, context) -> !(context instanceof ServerRequestObservationContext web
                && web.getCarrier() != null && web.getCarrier().getRequestURI().startsWith("/actuator"));
    }
}
