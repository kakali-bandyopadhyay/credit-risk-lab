package dev.creditrisklab.service.curve;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

public record CurveRequest(
        @NotNull LocalDate asOf,
        @NotEmpty List<@NotNull @Valid Quote> quotes,
        @Schema(description = "Recovery fraction from 0 to 1; unit is a dimensionless probability")
        @DecimalMin("0.0") BigDecimal recovery,
        @Schema(description = "Flat continuously compounded discount rate as a decimal; unit is decimal_rate")
        BigDecimal rate) {

    public record Quote(
            @Schema(description = "Quote maturity in years") @Positive int tenorYears,
            @Schema(description = "Quoted spread in basis points (bp)")
            @NotNull @DecimalMin("0.0") BigDecimal spreadBp) {}
}
