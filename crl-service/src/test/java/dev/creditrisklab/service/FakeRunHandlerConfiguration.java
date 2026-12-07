package dev.creditrisklab.service;

import tools.jackson.databind.json.JsonMapper;
import dev.creditrisklab.service.runs.ControlledRunHandler;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

@TestConfiguration
public class FakeRunHandlerConfiguration {
    @Bean ControlledRunHandler varRunHandler(JsonMapper mapper) { return new ControlledRunHandler("var", mapper); }
    @Bean ControlledRunHandler stressRunHandler(JsonMapper mapper) { return new ControlledRunHandler("stress", mapper); }
}
