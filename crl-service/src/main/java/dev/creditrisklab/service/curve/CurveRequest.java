package dev.creditrisklab.service.curve;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record CurveRequest(
        @NotNull LocalDate asOf,
        @NotEmpty List<@NotNull @Valid Quote> quotes,
        @DecimalMin("0.0") BigDecimal recovery,
        BigDecimal rate) {

    public record Quote(@Positive int tenorYears, @NotNull @DecimalMin("0.0") BigDecimal spreadBp) {}
}
