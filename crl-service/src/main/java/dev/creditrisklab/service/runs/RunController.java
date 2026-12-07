package dev.creditrisklab.service.runs;

import tools.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;

@RestController
@RequestMapping("/api/v1")
public class RunController {
    private final RunService runs;
    public RunController(RunService runs) { this.runs = runs; }

    @PostMapping({"/var/runs", "/stress/runs", "/clo/runs"})
    @Operation(summary = "Submit a VaR, stress, or CLO run asynchronously")
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "Accepted; poll the Location URL"),
            @ApiResponse(responseCode = "200", description = "Existing completed run returned"),
            @ApiResponse(responseCode = "400", description = "Invalid request"),
            @ApiResponse(responseCode = "501", description = "No handler is registered for this run kind"),
            @ApiResponse(responseCode = "503", description = "Run capacity or submission unavailable")})
    public ResponseEntity<?> submit(HttpServletRequest request,
            @RequestBody JsonNode body, @RequestParam(name = "retry", defaultValue = "false") boolean retry) {
        String path = request.getRequestURI();
        String kind = path.contains("/var/") ? "var" : path.contains("/stress/") ? "stress" : "clo";
        RunService.Submission submission = runs.submit(kind, body, retry);
        RunModels.RunView view = submission.view();
        if (submission.accepted()) {
            return ResponseEntity.accepted().location(URI.create("/api/v1/runs/" + view.runId()))
                    .body(new RunModels.AcceptedRun(view.runId(), "RUNNING", view.queued()));
        }
        return ResponseEntity.ok(view);
    }

    @GetMapping("/runs/{runId}")
    @Operation(summary = "Get asynchronous run status and terminal results or error")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Current run status"),
            @ApiResponse(responseCode = "404", description = "Run not found")})
    public RunModels.RunView get(@PathVariable String runId) { return runs.get(runId); }
}
