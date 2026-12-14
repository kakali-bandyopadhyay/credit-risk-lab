package dev.creditrisklab.service.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import dev.creditrisklab.core.cds.HazardOutOfRangeException;
import dev.creditrisklab.core.math.NonConvergenceException;
import dev.creditrisklab.service.runs.RunService;
import dev.creditrisklab.service.runs.LimitsService;
import java.net.URI;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail handleValidation(MethodArgumentNotValidException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Request validation failed.");
        problem.setTitle("Invalid request");
        problem.setType(URI.create("urn:crl:problem:validation"));
        problem.setProperty("errors", exception.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage()).toList());
        return problem;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail handleIllegalArgument(IllegalArgumentException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                exception.getMessage() == null ? "Invalid request." : exception.getMessage());
        problem.setTitle("Invalid request");
        problem.setType(URI.create("urn:crl:problem:validation"));
        return problem;
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpected(Exception exception) {
        if (exception instanceof ErrorResponse errorResponse) {
            return handleErrorResponse(errorResponse);
        }
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "The request could not be completed.");
        problem.setTitle("Internal server error");
        problem.setType(URI.create("urn:crl:problem:internal-error"));
        return new ResponseEntity<>(problem, HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private ResponseEntity<ProblemDetail> handleErrorResponse(ErrorResponse exception) {
        HttpStatusCode status = exception.getStatusCode();
        String slug = switch (status.value()) {
            case 404 -> "not-found";
            case 405 -> "method-not-allowed";
            case 415 -> "unsupported-media-type";
            default -> Integer.toString(status.value());
        };
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, "The request could not be completed.");
        problem.setTitle(status.toString());
        problem.setType(URI.create("urn:crl:problem:" + slug));
        return new ResponseEntity<>(problem, exception.getHeaders(), status);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ProblemDetail> handleStatus(ResponseStatusException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(exception.getStatusCode(),
                exception.getReason() == null ? "The request could not be completed." : exception.getReason());
        boolean capacity = exception.getStatusCode().value() == 503
                && exception.getReason() != null && exception.getReason().startsWith("run-capacity");
        String slug = switch (exception.getStatusCode().value()) {
            case 400 -> "validation";
            case 404 -> "not-found";
            case 409 -> "hash-collision";
            case 503 -> capacity ? "run-capacity" : "submit-rejected";
            default -> "request-error";
        };
        problem.setType(URI.create("urn:crl:problem:" + slug));
        problem.setTitle(capacity ? "Run capacity reached" : exception.getStatusCode().toString());
        if (exception.getStatusCode().value() == 503) {
            var headers = new org.springframework.http.HttpHeaders();
            headers.set("Retry-After", "30");
            return new ResponseEntity<>(problem, headers, exception.getStatusCode());
        }
        return new ResponseEntity<>(problem, exception.getStatusCode());
    }

    @ExceptionHandler(HazardOutOfRangeException.class)
    ProblemDetail handleHazardOutOfRange(HazardOutOfRangeException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, exception.getMessage());
        problem.setTitle("CDS hazard out of range");
        problem.setType(URI.create("urn:crl:problem:hazard-out-of-range"));
        problem.setProperty("tenor", exception.tenor());
        problem.setProperty("side", exception.side().name());
        return problem;
    }

    @ExceptionHandler(NonConvergenceException.class)
    ProblemDetail handleNonConvergence(NonConvergenceException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, exception.getMessage());
        problem.setTitle("CDS bootstrap did not converge");
        problem.setType(URI.create("urn:crl:problem:non-convergence"));
        return problem;
    }

    @ExceptionHandler(RunService.RunNotImplementedException.class)
    ProblemDetail handleNotImplemented(RunService.RunNotImplementedException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_IMPLEMENTED, exception.getMessage());
        problem.setTitle("Run kind not implemented");
        problem.setType(URI.create("urn:crl:problem:not-implemented"));
        problem.setProperty("kind", exception.kind());
        return problem;
    }

    @ExceptionHandler(LimitsService.MissingVarRunException.class)
    ProblemDetail handleMissingVarRun(LimitsService.MissingVarRunException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, exception.getMessage());
        problem.setTitle("VaR run unavailable"); problem.setType(URI.create("urn:crl:problem:var-run-unavailable"));
        problem.setProperty("runId", exception.runId); problem.setProperty("status", exception.status);
        problem.setProperty("hint", "submit POST /api/v1/var/runs first"); return problem;
    }
}
