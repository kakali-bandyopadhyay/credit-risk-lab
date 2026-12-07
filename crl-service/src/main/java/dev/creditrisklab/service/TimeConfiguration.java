package dev.creditrisklab.service;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@Configuration
class TimeConfiguration {
    @Bean Clock utcClock() { return Clock.systemUTC(); }
    @Bean @ConditionalOnMissingBean(MeterRegistry.class)
    MeterRegistry localMeterRegistry() { return new SimpleMeterRegistry(); }
}
