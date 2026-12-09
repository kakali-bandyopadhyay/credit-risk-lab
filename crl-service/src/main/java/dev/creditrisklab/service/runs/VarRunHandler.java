package dev.creditrisklab.service.runs;

import java.time.LocalDate;
import java.util.List;
import dev.creditrisklab.service.config.BookCurrency;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static dev.creditrisklab.service.runs.RunModels.RunResult;

public final class VarRunHandler implements RunHandler {
    private final JsonMapper mapper;
    private final CreditRiskRunEngine engine;

    public VarRunHandler(JsonMapper mapper, JdbcClient jdbc, BookCurrency currency) {
        this.mapper = mapper;
        this.engine = new CreditRiskRunEngine(jdbc, currency);
    }

    @Override public String kind() { return "var"; }

    @Override public void validate(JsonNode request) {
        try {
            if (request == null || !request.isObject()) throw new IllegalArgumentException("request body must be an object");
            LocalDate asOf = date(request);
            string(request, "book", CreditRiskRunEngine.DEFAULT_BOOK);
            int window = integer(request, "window", 500);
            int backtest = integer(request, "backtestDays", 250);
            if (window < 250 || window > 1000) throw new IllegalArgumentException("window must be between 250 and 1000");
            if (backtest < 0 || backtest > 500) throw new IllegalArgumentException("backtestDays must be between 0 and 500");
        } catch (RuntimeException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    @Override public List<RunResult> execute(String canonicalInput, CancellationToken cancellationToken) throws JacksonException {
        JsonNode root = mapper.readTree(canonicalInput).get("request");
        return engine.var(date(root), string(root, "book", CreditRiskRunEngine.DEFAULT_BOOK),
                integer(root, "window", 500), integer(root, "backtestDays", 250), cancellationToken);
    }

    private static LocalDate date(JsonNode request) {
        JsonNode node = request.get("asOf");
        if (node == null) return CreditRiskRunEngine.DEFAULT_AS_OF;
        if (!node.isString()) throw new IllegalArgumentException("asOf must be an ISO date string");
        return LocalDate.parse(node.asString());
    }
    static String string(JsonNode request, String field, String defaultValue) {
        JsonNode node = request.get(field);
        if (node == null) return defaultValue;
        if (!node.isString() || node.asString().isBlank()) throw new IllegalArgumentException(field + " must be a non-empty string");
        return node.asString();
    }
    static int integer(JsonNode request, String field, int defaultValue) {
        JsonNode node = request.get(field);
        if (node == null) return defaultValue;
        if (!node.isIntegralNumber() || !node.canConvertToInt()) throw new IllegalArgumentException(field + " must be an integer");
        return node.asInt();
    }
}
