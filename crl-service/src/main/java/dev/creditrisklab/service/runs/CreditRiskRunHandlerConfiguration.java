package dev.creditrisklab.service.runs;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import dev.creditrisklab.service.config.BookCurrency;
import tools.jackson.databind.json.JsonMapper;

/** Registers the C2 handlers unless a test or deployment provides its own handlers. */
@Configuration(proxyBeanMethods = false)
public class CreditRiskRunHandlerConfiguration {
    @Bean
    @ConditionalOnMissingBean(name = "varRunHandler")
    VarRunHandler varRunHandler(JsonMapper mapper, JdbcClient jdbc, BookCurrency currency) { return new VarRunHandler(mapper, jdbc, currency); }

    @Bean
    @ConditionalOnMissingBean(name = "stressRunHandler")
    StressRunHandler stressRunHandler(JsonMapper mapper, JdbcClient jdbc, BookCurrency currency) { return new StressRunHandler(mapper, jdbc, currency); }
}
