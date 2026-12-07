package dev.creditrisklab.service.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class ApiRouteErrorIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("credit_risk_lab").withUsername("test").withPassword("test");
    @Container static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureContainers(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired MockMvc mvc;

    @Test
    void unknownRouteReturnsTyped404WithoutStackTrace() throws Exception {
        var response = mvc.perform(get("/no-such-route"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("urn:crl:problem:not-found"))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("\tat ");
    }

    @Test
    void unsupportedMethodReturnsTyped405WithoutStackTrace() throws Exception {
        var response = mvc.perform(delete("/api/v1/curves"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.type").value("urn:crl:problem:method-not-allowed"))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("\tat ");
    }

    @Test
    void unsupportedRequestMediaTypeReturnsTyped415WithoutStackTrace() throws Exception {
        var response = mvc.perform(post("/api/v1/risk/cds").contentType("text/plain").content("not-json"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.type").value("urn:crl:problem:unsupported-media-type"))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("\tat ");
    }

    @Test
    void swaggerUiPathRedirectsToUi() throws Exception {
        mvc.perform(get("/swagger-ui"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("/swagger-ui/")));
    }

    @Test
    void openApiDocumentHasConfiguredTitleAndVersion() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("credit-risk-lab API"))
                .andExpect(jsonPath("$.info.version").value("0.1.0"));
    }
}
