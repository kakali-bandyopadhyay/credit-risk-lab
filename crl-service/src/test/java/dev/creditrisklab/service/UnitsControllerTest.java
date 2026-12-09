package dev.creditrisklab.service;

import dev.creditrisklab.core.cds.CdsQuote;
import dev.creditrisklab.service.config.BookCurrency;
import dev.creditrisklab.service.curve.CurveController;
import dev.creditrisklab.service.curve.CurveResponse;
import dev.creditrisklab.service.curve.CurveService;
import dev.creditrisklab.service.risk.CdsRiskController;
import dev.creditrisklab.service.risk.CdsRiskRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UnitsControllerTest {
    @Test
    void curveResponseCarriesUnitsOnEveryNumericSeries() {
        CurveService service = mock(CurveService.class);
        var response = new CurveResponse("curve", "k1-v0.1", LocalDate.parse("2026-12-03"),
                new CurveResponse.UnitValues("years", List.of(1.0, 5.0)),
                new CurveResponse.UnitValues("bp", List.of(50.0, 100.0)),
                new CurveResponse.UnitValues("per_year", List.of(0.01, 0.02)),
                new CurveResponse.UnitValues("probability", List.of(0.99, 0.95)), Instant.EPOCH);
        when(service.get("curve")).thenReturn(response);

        var actual = new CurveController(service).get("curve");

        assertThat(actual.tenors().unit()).isEqualTo("years");
        assertThat(actual.spreadsBp().unit()).isEqualTo("bp");
        assertThat(actual.hazardRates().unit()).isEqualTo("per_year");
        assertThat(actual.survival().unit()).isEqualTo("probability");
    }

    @Test
    void cdsRiskResponseCarriesUnitPerMetric() {
        CurveService service = mock(CurveService.class);
        when(service.pricingInput("curve")).thenReturn(new CurveService.PricingInput(List.of(
                new CdsQuote(1, 0.0042526883), new CdsQuote(3, 0.0056702511),
                new CdsQuote(5, 0.0070878138), new CdsQuote(7, 0.0077965952),
                new CdsQuote(10, 0.0085053765)), 0.03, 0.4));
        var request = new CdsRiskRequest("curve", List.of(new CdsRiskRequest.PositionInput("P-1",
                CdsRiskRequest.Side.SELLER, new BigDecimal("18000000"), new BigDecimal("100"), new BigDecimal("5"))));

        var result = new CdsRiskController(service, new BookCurrency("USD")).risk(request).positions().getFirst();

        assertThat(result.mtm().unit()).isEqualTo("USD");
        assertThat(result.rpv01().unit()).isEqualTo("annuity_factor");
        assertThat(result.parSpread().unit()).isEqualTo("decimal_rate");
        assertThat(result.cs01Parallel().unit()).isEqualTo("USD/bp");
        assertThat(result.cs01Bucketed().unit()).isEqualTo("USD/bp");
        assertThat(result.cs01Bucketed().values()).containsKey(1.0);
        assertThat(result.jtd().unit()).isEqualTo("USD");
    }
}
