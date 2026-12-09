package dev.creditrisklab.service.runs;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import dev.creditrisklab.service.config.BookCurrency;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static dev.creditrisklab.service.runs.RunModels.RunResult;

public final class StressRunHandler implements RunHandler {
    private static final List<String> STRESSES = List.of("IG100_HY300", "DECOMP_IG25_HY250", "DEFAULT_LARGEST_JTD_LOSS");
    private final JsonMapper mapper;
    private final CreditRiskRunEngine engine;

    public StressRunHandler(JsonMapper mapper, JdbcClient jdbc, BookCurrency currency) { this.mapper = mapper; this.engine = new CreditRiskRunEngine(jdbc, currency); }
    @Override public String kind() { return "stress"; }

    @Override public void validate(JsonNode request) {
        try {
            if (request == null || !request.isObject()) throw new IllegalArgumentException("request body must be an object");
            date(request);
            VarRunHandler.string(request, "book", CreditRiskRunEngine.DEFAULT_BOOK);
            ids(request);
        } catch (RuntimeException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    @Override public List<RunResult> execute(String canonicalInput, CancellationToken cancellationToken) throws JacksonException {
        JsonNode root = mapper.readTree(canonicalInput).get("request");
        return engine.stresses(date(root), VarRunHandler.string(root, "book", CreditRiskRunEngine.DEFAULT_BOOK),
                ids(root), cancellationToken);
    }

    private static LocalDate date(JsonNode request) {
        JsonNode node = request.get("asOf");
        if (node == null) return CreditRiskRunEngine.DEFAULT_AS_OF;
        if (!node.isString()) throw new IllegalArgumentException("asOf must be an ISO date string");
        return LocalDate.parse(node.asString());
    }
    private static List<String> ids(JsonNode request) {
        JsonNode node = request.get("scenarios");
        if (node == null) return List.of();
        if (!node.isArray()) throw new IllegalArgumentException("scenarios must be an array of ids");
        List<String> ids = new ArrayList<>();
        for (JsonNode id : node) {
            if (!id.isString() || !STRESSES.contains(id.asString())) throw new IllegalArgumentException("unknown stress scenario: " + id);
            ids.add(id.asString());
        }
        return ids.stream().distinct().toList();
    }
}
