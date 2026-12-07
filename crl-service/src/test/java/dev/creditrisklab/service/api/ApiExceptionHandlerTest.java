package dev.creditrisklab.service.api;

import dev.creditrisklab.core.math.NonConvergenceException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

class ApiExceptionHandlerTest {
    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    @Test
    void nonConvergenceHasTyped422ProblemDetailWithoutStackTrace() {
        var problem = handler.handleNonConvergence(new NonConvergenceException(100, 0.2, 0.1, 0.03));
        assertThat(problem.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.value());
        assertThat(problem.getType().toString()).isEqualTo("urn:crl:problem:non-convergence");
        assertThat(problem.getDetail()).contains("no convergence");
        assertThat(problem.getDetail()).doesNotContain("\tat ");
    }
}
