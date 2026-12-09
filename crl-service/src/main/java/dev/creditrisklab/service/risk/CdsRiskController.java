package dev.creditrisklab.service.risk;

import dev.creditrisklab.core.cds.CdsPosition;
import dev.creditrisklab.core.cds.CdsPricer;
import dev.creditrisklab.core.cds.CdsSide;
import dev.creditrisklab.core.cds.HazardCurve;
import dev.creditrisklab.service.curve.CurveService;
import dev.creditrisklab.service.config.BookCurrency;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;

@RestController
@RequestMapping("/api/v1/risk/cds")
public class CdsRiskController {
    private final CurveService curves;
    private final BookCurrency currency;
    public CdsRiskController(CurveService curves, BookCurrency currency) { this.curves = curves; this.currency = currency; }

    @PostMapping
    @ResponseStatus(HttpStatus.OK)
    @Operation(summary = "Calculate CDS position risk from a stored curve")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Position risk results"),
            @ApiResponse(responseCode = "400", description = "Invalid position or maturity beyond the curve"),
            @ApiResponse(responseCode = "404", description = "Curve not found"),
            @ApiResponse(responseCode = "422", description = "Hazard out of range or non-convergence")})
    public CdsRiskResponse risk(@Valid @RequestBody CdsRiskRequest request) {
        CurveService.PricingInput input = curves.pricingInput(request.curveId());
        double lastCurveTenor = input.quotes().stream().mapToDouble(q -> q.tenorYears()).max().orElseThrow();
        for (CdsRiskRequest.PositionInput position : request.positions()) {
            if (position.tenorYears().doubleValue() > lastCurveTenor) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "position " + position.positionId() + " maturity " + position.tenorYears()
                    + "Y exceeds last curve tenor " + lastCurveTenor + "Y");
            }
        }
        CdsPricer pricer = new CdsPricer(input.rate(), input.recovery());
        HazardCurve curve = pricer.curve(input.quotes());
        List<CdsRiskResponse.PositionRisk> results = request.positions().stream().map(position -> {
            CdsSide side = position.side() == CdsRiskRequest.Side.BUYER ? CdsSide.BUYER : CdsSide.SELLER;
            CdsPosition cds = new CdsPosition(side, position.notional().doubleValue(),
                    position.couponBp().movePointLeft(4).doubleValue(), position.tenorYears().doubleValue());
            return new CdsRiskResponse.PositionRisk(position.positionId(),
                    new CdsRiskResponse.UnitValue(pricer.mtm(curve, cds), currency.code()),
                    new CdsRiskResponse.UnitValue(pricer.rpv01(curve, cds.tenorYears()), "annuity_factor"),
                    new CdsRiskResponse.UnitValue(pricer.parSpread(curve, cds.tenorYears()), "decimal_rate"),
                    new CdsRiskResponse.UnitValue(pricer.cs01Parallel(input.quotes(), cds), currency.perBasisPoint()),
                    new CdsRiskResponse.UnitMap(currency.perBasisPoint(), pricer.cs01Bucketed(input.quotes(), cds)),
                    new CdsRiskResponse.UnitValue(pricer.jtd(curve, cds), currency.code()));
        }).toList();
        return new CdsRiskResponse(results);
    }
}
