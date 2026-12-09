package dev.creditrisklab.service.curve;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import dev.creditrisklab.core.cds.CdsQuote;
import dev.creditrisklab.core.cds.CdsPricer;
import dev.creditrisklab.core.cds.HazardCurve;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.dao.DataAccessException;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CurveService {
    static final String MODEL_VERSION = "k1-v0.1";
    private static final Duration CACHE_TTL = Duration.ofHours(24);
    private final JdbcClient jdbc;
    private final StringRedisTemplate redis;
    private final JsonMapper mapper;
    private final MeterRegistry meters;

    public CurveService(JdbcClient jdbc, StringRedisTemplate redis, JsonMapper mapper, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.redis = redis;
        this.mapper = mapper;
        this.meters = meters;
    }

    public SaveResult save(CurveRequest request) {
        Normalized normalized = normalize(request);
        HazardCurve curve = new CdsPricer(normalized.rate().doubleValue(), normalized.recovery().doubleValue())
                .curve(normalized.quotes());
        String canonical = write(normalized.canonical());
        String id = sha256(canonical);
        List<Double> hazards = boxed(curve.hazards());
        List<Double> survival = new ArrayList<>();
        for (double tenor : curve.knots()) survival.add(curve.survival(tenor));
        String hazardsJson = write(hazards);
        String survivalJson = write(survival);
        String inserted = jdbc.sql("""
                INSERT INTO cds_curve (curve_id, canonical_input, model_version, as_of, hazard_rates, survival)
                VALUES (:id, CAST(:input AS jsonb), :version, :asOf, CAST(:hazards AS jsonb), CAST(:survival AS jsonb))
                ON CONFLICT (curve_id) DO NOTHING RETURNING curve_id
                """)
                .param("id", id).param("input", canonical).param("version", MODEL_VERSION)
                .param("asOf", normalized.asOf()).param("hazards", hazardsJson).param("survival", survivalJson)
                .query(String.class).optional().orElse(null);
        if (inserted == null) {
            String existing = jdbc.sql("SELECT canonical_input::text FROM cds_curve WHERE curve_id = :id")
                    .param("id", id).query(String.class).single();
            if (!json(existing).equals(json(canonical))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "curve hash collision");
            }
            return new SaveResult(false, get(id));
        }
        CurveResponse response = readFromDatabase(id);
        cache(response);
        return new SaveResult(true, response);
    }

    public CurveResponse get(String id) {
        try {
            String cached = redis.opsForValue().get(cacheKey(id));
            if (cached != null) {
                meters.counter("crl.curve.cache", "outcome", "hit").increment();
                return parseResponse(cached);
            }
            meters.counter("crl.curve.cache", "outcome", "miss").increment();
        } catch (DataAccessException ignored) {
            // Redis is an optional read-through cache; Postgres remains authoritative.
            meters.counter("crl.curve.cache", "outcome", "miss").increment();
        }
        CurveResponse response;
        try {
            response = readFromDatabase(id);
        } catch (org.springframework.dao.EmptyResultDataAccessException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "curve not found");
        }
        cache(response);
        return response;
    }

    public PricingInput pricingInput(String id) {
        try {
            String canonical = jdbc.sql("SELECT canonical_input::text FROM cds_curve WHERE curve_id = :id")
                    .param("id", id).query(String.class).single();
            JsonNode input = json(canonical);
            List<CdsQuote> quotes = new ArrayList<>();
            for (JsonNode q : input.path("quotes")) {
                quotes.add(new CdsQuote(q.path("tenor_years").asDouble(),
                        new BigDecimal(q.path("spread_bp").asText()).movePointLeft(4).doubleValue()));
            }
            return new PricingInput(quotes, new BigDecimal(input.path("rate").asText()).doubleValue(),
                    new BigDecimal(input.path("recovery").asText()).doubleValue());
        } catch (org.springframework.dao.EmptyResultDataAccessException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "curve not found");
        }
    }

    private CurveResponse readFromDatabase(String id) {
        return jdbc.sql("""
                SELECT curve_id, model_version, as_of, canonical_input::text, hazard_rates::text,
                       survival::text, created_at
                FROM cds_curve WHERE curve_id = :id
                """).param("id", id).query((rs, row) -> {
            JsonNode input = json(rs.getString("canonical_input"));
            List<Double> tenors = new ArrayList<>(), spreads = new ArrayList<>();
            for (JsonNode q : input.path("quotes")) {
                tenors.add(q.path("tenor_years").asDouble());
                spreads.add(new BigDecimal(q.path("spread_bp").asText()).doubleValue());
            }
            return new CurveResponse(rs.getString("curve_id"), rs.getString("model_version"),
                    rs.getObject("as_of", LocalDate.class),
                    new CurveResponse.UnitValues("years", tenors),
                    new CurveResponse.UnitValues("bp", spreads),
                    new CurveResponse.UnitValues("per_year", doubles(json(rs.getString("hazard_rates")))),
                    new CurveResponse.UnitValues("probability", doubles(json(rs.getString("survival")))),
                    rs.getTimestamp("created_at").toInstant());
        }).single();
    }

    private Normalized normalize(CurveRequest request) {
        if (request == null || request.asOf() == null || request.quotes() == null || request.quotes().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "asOf and quotes are required");
        }
        BigDecimal recovery = request.recovery() == null ? BigDecimal.valueOf(CdsPricer.DEFAULT_RECOVERY) : request.recovery();
        BigDecimal rate = request.rate() == null ? BigDecimal.valueOf(CdsPricer.DEFAULT_RATE) : request.rate();
        if (request.quotes().stream().anyMatch(java.util.Objects::isNull)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "quotes must not contain null");
        }
        if (recovery.compareTo(BigDecimal.ZERO) < 0 || recovery.compareTo(BigDecimal.ONE) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "recovery must be in [0, 1]");
        }
        var sorted = request.quotes().stream().sorted(Comparator.comparingInt(CurveRequest.Quote::tenorYears)).toList();
        List<CdsQuote> quotes = new ArrayList<>();
        ObjectNode canonical = mapper.createObjectNode();
        canonical.put("as_of", request.asOf().toString());
        canonical.put("model_version", MODEL_VERSION);
        var quoteArray = canonical.putArray("quotes");
        int previous = 0;
        for (CurveRequest.Quote q : sorted) {
            if (q.tenorYears() <= previous || q.spreadBp() == null || q.spreadBp().signum() < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "tenors must be positive and unique; spreads non-negative");
            }
            previous = q.tenorYears();
            BigDecimal spreadBp = q.spreadBp().setScale(6, RoundingMode.HALF_EVEN);
            quotes.add(new CdsQuote(q.tenorYears(), spreadBp.movePointLeft(4).doubleValue()));
            var quote = quoteArray.addObject();
            quote.put("spread_bp", spreadBp.toPlainString());
            quote.put("tenor_years", q.tenorYears());
        }
        canonical.put("rate", decimal(rate));
        canonical.put("recovery", decimal(recovery));
        return new Normalized(request.asOf(), quotes, canonical, rate, recovery);
    }

    private void cache(CurveResponse response) {
        try { redis.opsForValue().set(cacheKey(response.curveId()), write(response), CACHE_TTL); }
        catch (DataAccessException ignored) { meters.counter("crl.curve.cache", "outcome", "miss").increment(); }
    }
    private static String cacheKey(String id) { return "curve:" + id; }
    private String write(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (JacksonException ex) { throw new IllegalStateException("JSON serialization failed", ex); }
    }
    private JsonNode json(String value) {
        try { return mapper.readTree(value); }
        catch (JacksonException ex) { throw new IllegalStateException("stored JSON is invalid", ex); }
    }
    private CurveResponse parseResponse(String value) {
        try { return mapper.readValue(value, CurveResponse.class); }
        catch (JacksonException ex) { throw new IllegalStateException("cached curve is invalid", ex); }
    }
    private List<Double> doubles(JsonNode node) {
        List<Double> result = new ArrayList<>(); node.forEach(v -> result.add(v.asDouble())); return result;
    }
    private static List<Double> boxed(double[] values) { return java.util.Arrays.stream(values).boxed().toList(); }
    private static String decimal(BigDecimal value) { return value.setScale(10, RoundingMode.HALF_EVEN).toPlainString(); }
    private static String sha256(String input) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    private record Normalized(LocalDate asOf, List<CdsQuote> quotes, ObjectNode canonical,
                              BigDecimal rate, BigDecimal recovery) {}
    public record PricingInput(List<CdsQuote> quotes, double rate, double recovery) {}
    public record SaveResult(boolean created, CurveResponse curve) {}
}
