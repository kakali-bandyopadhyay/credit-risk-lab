package dev.creditrisklab.service.runs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import dev.creditrisklab.service.config.BookCurrency;

class RunHandlerValidationTest {
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final VarRunHandler var = new VarRunHandler(mapper, null, new BookCurrency("USD"));
    private final StressRunHandler stress = new StressRunHandler(mapper, null, new BookCurrency("USD"));

    @Test
    void acceptsVarDefaultsAndBounds() throws Exception {
        var.validate(mapper.readTree("{}"));
        var.validate(mapper.readTree("{\"asOf\":\"2026-12-03\",\"book\":\"SYNTHETIC-CDS\",\"window\":1000,\"backtestDays\":0}"));
    }

    @Test
    void rejectsVarRangeAndMalformedDateAs400() throws Exception {
        ResponseStatusException range = assertThrows(ResponseStatusException.class,
                () -> var.validate(mapper.readTree("{\"window\":249}")));
        assertThat(range.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        ResponseStatusException date = assertThrows(ResponseStatusException.class,
                () -> var.validate(mapper.readTree("{\"asOf\":\"bad-date\"}")));
        assertThat(date.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void acceptsAllStressIdsAndRejectsUnknownIdsAs400() throws Exception {
        stress.validate(mapper.readTree("{}"));
        stress.validate(mapper.readTree("{\"scenarios\":[\"IG100_HY300\",\"DECOMP_IG25_HY250\",\"DEFAULT_LARGEST_JTD_LOSS\"]}"));
        ResponseStatusException unknown = assertThrows(ResponseStatusException.class,
                () -> stress.validate(mapper.readTree("{\"scenarios\":[\"NOT_A_STRESS\"]}")));
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
