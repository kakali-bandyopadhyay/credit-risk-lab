package dev.creditrisklab.service.runs;

import dev.creditrisklab.service.config.BookCurrency;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MeasureUnitsTest {
    @Test
    void registryCoversAllMeasuresEmittedByVarAndStress() {
        var currency = new BookCurrency("USD");
        List<String> measures = List.of("VAR_99", "VAR_99_SENS", "ES_975", "ES_975_SENS", "ES_99",
                "BACKTEST_VAR", "SCENARIO_LOSS", "VAR_CONTRIBUTION", "PNL_GAP_MAX", "PNL_GAP_RMS",
                "STRESS_PNL", "STRESS_PNL_BY_BUCKET", "BACKTEST_EXCEPTIONS", "FLOOR_HITS", "KUPIEC_LR",
                "KUPIEC_PVALUE", "MAX_HAZARD", "TRAFFIC_LIGHT");
        assertThat(measures).allSatisfy(measure -> {
            String unit = MeasureUnits.unitFor(measure, currency);
            assertThat(unit).isIn("USD", "USD/bp", "bp", "decimal_rate", "annuity_factor", "per_year",
                    "probability", "statistic", "count", "code", "years");
        });
    }

    @Test
    void unknownMeasureFailsClosed() {
        assertThatThrownBy(() -> MeasureUnits.unitFor("NEW_UNREGISTERED_MEASURE", new BookCurrency("USD")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("unmapped run measure");
    }

    @Test
    void currencyUnitsComeFromConfiguredBookCurrency() {
        var currency = new BookCurrency("EUR");
        assertThat(MeasureUnits.unitFor("VAR_99", currency)).isEqualTo("EUR");
        assertThat(MeasureUnits.unitFor("VAR_CONTRIBUTION", currency)).isEqualTo("EUR");
    }

    @Test
    void s42ResponseUnitsStayInsideTheClosedVocabulary() {
        var currency = new BookCurrency("USD");
        List<String> responseUnits = List.of(
                currency.code(), currency.perBasisPoint(), "count", "years", "bp", "decimal_rate",
                "annuity_factor", "per_year", "probability", "statistic", "code");
        assertThat(responseUnits).allSatisfy(unit -> assertThat(MeasureUnits.isKnownUnit(unit, currency)).isTrue());
        assertThat(MeasureUnits.isKnownUnit("milliseconds", currency)).isFalse();
    }
}
