package dev.creditrisklab.service.runs;

import java.util.List;
import static dev.creditrisklab.service.runs.RunModels.RunResult;

/** A model-specific run implementation registered under one run kind. */
public interface RunHandler {
    String kind();
    default void validate(tools.jackson.databind.JsonNode request) {}
    List<RunResult> execute(String canonicalInput, CancellationToken cancellationToken) throws Exception;
}
