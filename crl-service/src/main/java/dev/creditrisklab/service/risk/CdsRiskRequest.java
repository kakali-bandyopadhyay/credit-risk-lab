package dev.creditrisklab.service.risk;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

public record CdsRiskRequest(@NotBlank String curveId, @NotEmpty List<@NotNull @Valid PositionInput> positions) {
    public record PositionInput(@NotBlank String positionId, @NotNull Side side,
                                @Schema(description = "Positive notional in the configured book currency (default: USD)")
                                @NotNull @DecimalMin(value="0.0", inclusive=false) BigDecimal notional,
                                @Schema(description = "Contract coupon in basis points (bp)")
                                @NotNull @DecimalMin("0.0") BigDecimal couponBp,
                                @Schema(description = "Position maturity in years")
                                @NotNull @DecimalMin(value="0.0", inclusive=false) BigDecimal tenorYears) {}
    public enum Side { BUYER, SELLER }
}
