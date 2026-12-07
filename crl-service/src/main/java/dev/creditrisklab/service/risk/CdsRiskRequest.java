package dev.creditrisklab.service.risk;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.util.List;

public record CdsRiskRequest(@NotBlank String curveId, @NotEmpty List<@NotNull @Valid PositionInput> positions) {
    public record PositionInput(@NotBlank String positionId, @NotNull Side side,
                                @NotNull @DecimalMin(value="0.0", inclusive=false) BigDecimal notional,
                                @NotNull @DecimalMin("0.0") BigDecimal couponBp,
                                @NotNull @DecimalMin(value="0.0", inclusive=false) BigDecimal tenorYears) {}
    public enum Side { BUYER, SELLER }
}
