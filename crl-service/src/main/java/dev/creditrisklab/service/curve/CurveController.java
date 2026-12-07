package dev.creditrisklab.service.curve;

import dev.creditrisklab.core.cds.HazardOutOfRangeException;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;

@RestController
@RequestMapping("/api/v1/curves")
public class CurveController {
    private final CurveService curves;
    public CurveController(CurveService curves) { this.curves = curves; }

    @PostMapping
    @Operation(summary = "Bootstrap and persist a CDS curve idempotently")
    @ApiResponses({@ApiResponse(responseCode = "201", description = "Curve created"),
            @ApiResponse(responseCode = "200", description = "Identical curve already exists"),
            @ApiResponse(responseCode = "400", description = "Invalid quote request"),
            @ApiResponse(responseCode = "409", description = "Curve id hash collision"),
            @ApiResponse(responseCode = "422", description = "Hazard out of range or non-convergence")})
    public ResponseEntity<CurveResponse> create(@Valid @RequestBody CurveRequest request) {
        CurveService.SaveResult saved = curves.save(request);
        return ResponseEntity.status(saved.created() ? HttpStatus.CREATED : HttpStatus.OK).body(saved.curve());
    }

    @GetMapping("/{curveId}")
    @Operation(summary = "Read a stored curve through the Redis cache")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Stored curve"),
            @ApiResponse(responseCode = "404", description = "Curve not found")})
    public CurveResponse get(@PathVariable String curveId) { return curves.get(curveId); }
}
