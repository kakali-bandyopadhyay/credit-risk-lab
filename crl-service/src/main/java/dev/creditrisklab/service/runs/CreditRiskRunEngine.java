package dev.creditrisklab.service.runs;

import dev.creditrisklab.core.cds.CdsPosition;
import dev.creditrisklab.core.cds.CdsPricer;
import dev.creditrisklab.core.cds.CdsQuote;
import dev.creditrisklab.core.cds.CdsSide;
import dev.creditrisklab.core.cds.HazardCurve;
import dev.creditrisklab.core.cds.HazardOutOfRangeException;
import dev.creditrisklab.service.config.BookCurrency;
import dev.creditrisklab.core.var.HistoricalSimulation;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.apache.commons.math3.distribution.ChiSquaredDistribution;
import org.springframework.jdbc.core.simple.JdbcClient;

import static dev.creditrisklab.service.runs.RunModels.RunResult;

/** Database-backed implementation of the S4 C2 book valuation conventions. */
final class CreditRiskRunEngine {
    static final LocalDate DEFAULT_AS_OF = LocalDate.parse("2026-12-03");
    static final String DEFAULT_BOOK = "SYNTHETIC-CDS";
    static final List<String> BUCKETS = List.of("AA", "A", "BBB", "BB", "B", "CCC");
    static final Map<String, String> SERIES = Map.of("AA", "BAMLC0A2CAA", "A", "BAMLC0A3CA",
            "BBB", "BAMLC0A4CBBB", "BB", "BAMLH0A1HYBB", "B", "BAMLH0A2HYB", "CCC", "BAMLH0A3HYC");
    static final List<Double> TENORS = List.of(1.0, 3.0, 5.0, 7.0, 10.0);

    private final JdbcClient jdbc;
    private final BookCurrency currency;
    private final CdsPricer pricer = new CdsPricer(CdsPricer.DEFAULT_RATE, CdsPricer.DEFAULT_RECOVERY);

    CreditRiskRunEngine(JdbcClient jdbc, BookCurrency currency) { this.jdbc = jdbc; this.currency = currency; }

    List<RunResult> var(LocalDate asOf, String book, int window, int backtestDays,
                        CancellationToken cancellation) {
        List<BookPosition> positions = positions(asOf, book);
        if (positions.isEmpty()) throw new IllegalArgumentException("book has no positions: " + book);
        List<Scenario> scenarios = scenarios(asOf, window + backtestDays);
        List<Daily> daily = new ArrayList<>(scenarios.size());
        double maxHazard = 0.0;
        Map<String, Double> floorHits = new TreeMap<>();
        for (Scenario scenario : scenarios) {
            cancellation.throwIfCancelled();
            Map<String, Double> bucketPnl = new TreeMap<>();
            double fullPnl = 0.0;
            double sensitivityPnl = 0.0;
            for (BookPosition p : positions) {
                List<CdsQuote> shocked = new ArrayList<>(5);
                double[] realizedShifts = new double[5];
                for (int i = 0; i < 5; i++) {
                    double base = p.quotes().get(i).spreadDecimal();
                    double raw = base + scenario.shocksBp().get(p.bucket()) / 10000.0;
                    double shockedDecimal = Math.max(0.0001, raw);
                    if (raw < 0.0001) floorHits.merge(p.bucket(), 1.0, Double::sum);
                    realizedShifts[i] = (shockedDecimal - base) * 10000.0;
                    shocked.add(new CdsQuote(TENORS.get(i), shockedDecimal));
                }
                try {
                    HazardCurve curve = pricer.curve(shocked);
                    for (double hazard : curve.hazards()) maxHazard = Math.max(maxHazard, hazard);
                    double positionPnl = pricer.mtm(curve, p.position()) - p.baseMtm();
                    fullPnl += positionPnl;
                    bucketPnl.merge(p.bucket(), positionPnl, Double::sum);
                    for (var cs01 : p.cs01().entrySet()) {
                        int tenorIndex = TENORS.indexOf(cs01.getKey());
                        sensitivityPnl += cs01.getValue() * realizedShifts[tenorIndex];
                    }
                } catch (HazardOutOfRangeException | dev.creditrisklab.core.math.NonConvergenceException ex) {
                    double tenor = ex instanceof HazardOutOfRangeException h ? h.tenor() : Double.NaN;
                    throw new IllegalStateException("scenario " + scenario.date() + " failed for security_id "
                            + p.securityId() + " position_id " + p.positionId() + " tenor " + tenor + ": "
                            + ex.getMessage(), ex);
                }
            }
            daily.add(new Daily(scenario.date(), -fullPnl, -sensitivityPnl, bucketPnl));
        }
        if (maxHazard >= 5.0) throw new IllegalStateException("full-book guard max hazard is not below 5: " + maxHazard);

        int n = daily.size();
        double[] losses = daily.stream().mapToDouble(Daily::loss).toArray();
        double[] sensitivityLosses = daily.stream().mapToDouble(Daily::sensitivityLoss).toArray();
        // Scenario losses are date-ascending; the estimator operates on the most recent configured window.
        double[] varWindow = tail(losses, backtestDays, window);
        double[] sensWindow = tail(sensitivityLosses, backtestDays, window);
        double var99 = HistoricalSimulation.valueAtRisk(varWindow, .99);
        double es975 = HistoricalSimulation.expectedShortfall(varWindow, .975);
        double es99 = HistoricalSimulation.expectedShortfall(varWindow, .99);
        double varSens = HistoricalSimulation.valueAtRisk(sensWindow, .99);
        double esSens = HistoricalSimulation.expectedShortfall(sensWindow, .975);

        List<RunResult> out = new ArrayList<>();
        add(out, "BOOK", "VAR_99", "ALL", var99);
        add(out, "BOOK", "ES_975", "ALL", es975);
        add(out, "BOOK", "ES_99", "ALL", es99);
        add(out, "BOOK", "VAR_99_SENS", "ALL", varSens);
        add(out, "BOOK", "ES_975_SENS", "ALL", esSens);
        double maxGap = 0.0, sumSq = 0.0;
        for (int i = 0; i < n; i++) {
            double gap = daily.get(i).loss() - daily.get(i).sensitivityLoss();
            maxGap = Math.max(maxGap, Math.abs(gap)); sumSq += gap * gap;
            add(out, "BOOK", "SCENARIO_LOSS", daily.get(i).date().toString(), daily.get(i).loss());
        }
        add(out, "BOOK", "PNL_GAP_MAX", "ALL", maxGap);
        add(out, "BOOK", "PNL_GAP_RMS", "ALL", Math.sqrt(sumSq / n));
        add(out, "BOOK", "MAX_HAZARD", "ALL", maxHazard);
        BUCKETS.forEach(bucket -> add(out, "BOOK", "FLOOR_HITS", bucket, floorHits.getOrDefault(bucket, 0.0)));

        if (backtestDays > 0) {
            int exceptions = 0;
            for (int j = 0; j < backtestDays; j++) {
                int at = n - backtestDays + j;
                double[] trailing = new double[window];
                System.arraycopy(losses, at - window, trailing, 0, window);
                double backtestVar = HistoricalSimulation.valueAtRisk(trailing, .99);
                Daily observed = daily.get(at);
                if (observed.loss() > backtestVar) exceptions++;
                add(out, "BOOK", "BACKTEST_VAR", observed.date().toString(), backtestVar);
            }
            double lr = HistoricalSimulation.kupiecLikelihoodRatio(exceptions, backtestDays, .01);
            double pValue = 1.0 - new ChiSquaredDistribution(1).cumulativeProbability(lr);
            add(out, "BOOK", "BACKTEST_EXCEPTIONS", "ALL", exceptions);
            add(out, "BOOK", "KUPIEC_LR", "ALL", lr);
            add(out, "BOOK", "KUPIEC_PVALUE", "ALL", pValue);
            add(out, "BOOK", "TRAFFIC_LIGHT", "ALL", HistoricalSimulation.trafficLight(exceptions));
        }

        // The first descending-sort VaR observation wins ties by earlier date.
        int start = n - backtestDays - window;
        List<Daily> ordered = new ArrayList<>(daily.subList(start, n - backtestDays));
        ordered.sort(Comparator.comparingDouble(Daily::loss).reversed().thenComparing(Daily::date));
        Daily varDay = ordered.get(HistoricalSimulation.tailCount(window, .99) - 1);
        double contributionSum = 0.0;
        for (String bucket : BUCKETS) {
            double contribution = -varDay.bucketPnl().getOrDefault(bucket, 0.0);
            add(out, "BOOK", "VAR_CONTRIBUTION", bucket, contribution);
            contributionSum += contribution;
        }
        if (Math.abs(contributionSum - var99) > 1e-7 * Math.max(1.0, Math.abs(var99))) {
            throw new IllegalStateException("VaR contribution sum differs from portfolio VaR: " + contributionSum + " vs " + var99);
        }
        return out;
    }

    List<RunResult> stresses(LocalDate asOf, String book, List<String> ids,
                             CancellationToken cancellation) {
        List<BookPosition> positions = positions(asOf, book);
        if (positions.isEmpty()) throw new IllegalArgumentException("book has no positions: " + book);
        List<String> scenarios = ids.isEmpty() ? List.of("IG100_HY300", "DECOMP_IG25_HY250", "DEFAULT_LARGEST_JTD_LOSS") : ids;
        String defaultName = largestJtdName(positions);
        List<RunResult> out = new ArrayList<>();
        double maxHazard = 0.0;
        Map<String, Double> floorHits = new TreeMap<>();
        for (BookPosition p : positions) for (double hazard : p.baseCurve().hazards()) maxHazard = Math.max(maxHazard, hazard);
        for (String id : scenarios) {
            cancellation.throwIfCancelled();
            double total = 0.0;
            Map<String, Double> byBucket = new TreeMap<>();
            for (BookPosition p : positions) {
                double pnl;
                if (id.equals("DEFAULT_LARGEST_JTD_LOSS")) {
                    pnl = p.securityId().equals(defaultName) ? pricer.jtd(p.baseCurve(), p.position()) : 0.0;
                } else {
                    double shift = stressShift(id, p.bucket());
                    List<CdsQuote> quotes = new ArrayList<>();
                    for (CdsQuote q : p.quotes()) {
                        double shocked = q.spreadDecimal() + shift / 10000.0;
                        if (shocked < .0001) floorHits.merge(p.bucket(), 1.0, Double::sum);
                        quotes.add(new CdsQuote(q.tenorYears(), Math.max(.0001, shocked)));
                    }
                    try {
                        HazardCurve shockedCurve = pricer.curve(quotes);
                        for (double hazard : shockedCurve.hazards()) maxHazard = Math.max(maxHazard, hazard);
                        pnl = pricer.mtm(shockedCurve, p.position()) - p.baseMtm();
                    }
                    catch (HazardOutOfRangeException | dev.creditrisklab.core.math.NonConvergenceException ex) {
                        throw new IllegalStateException("stress " + id + " failed for security_id " + p.securityId()
                                + " position_id " + p.positionId() + " tenor "
                                + (ex instanceof HazardOutOfRangeException h ? h.tenor() : Double.NaN) + ": " + ex.getMessage(), ex);
                    }
                }
                total += pnl; byBucket.merge(p.bucket(), pnl, Double::sum);
            }
            add(out, "BOOK", "STRESS_PNL", id, total);
            byBucket.forEach((bucket, pnl) -> add(out, id, "STRESS_PNL_BY_BUCKET", bucket, pnl));
        }
        if (maxHazard >= 5.0) throw new IllegalStateException("stress guard max hazard is not below 5: " + maxHazard);
        add(out, "BOOK", "MAX_HAZARD", "ALL", maxHazard);
        BUCKETS.forEach(bucket -> add(out, "BOOK", "FLOOR_HITS", bucket, floorHits.getOrDefault(bucket, 0.0)));
        return out;
    }

    String defaultName(LocalDate asOf, String book) {
        return largestJtdName(positions(asOf, book));
    }

    BookMeasures bookMeasures(LocalDate asOf, String book) {
        List<BookPosition> positions = positions(asOf, book);
        if (positions.isEmpty()) throw new IllegalArgumentException("book has no positions: " + book);
        double igCs01 = 0.0, hyCs01 = 0.0, grossNotional = 0.0;
        List<PositionMeasure> positionMeasures = new ArrayList<>();
        Map<String, String> securityNames = new TreeMap<>();
        java.util.Set<String> seenPositions = new java.util.HashSet<>();
        for (BookPosition position : positions) {
            double cs01 = position.cs01().values().stream().mapToDouble(Double::doubleValue).sum();
            double jtdLoss = -pricer.jtd(position.baseCurve(), position.position());
            if (seenPositions.add(position.positionId())) grossNotional += position.position().notional();
            if (List.of("AA", "A", "BBB").contains(position.bucket())) igCs01 += cs01;
            else hyCs01 += cs01;
            securityNames.put(position.securityId(), position.securityName());
            positionMeasures.add(new PositionMeasure(position.positionId(), position.securityId(),
                    position.securityName(), position.bucket(), position.position().tenorYears(), cs01, jtdLoss,
                    position.position().notional()));
        }
        Map<String, Double> jtdLosses = new TreeMap<>();
        jtdByName(positions).forEach((securityId, signedJtd) -> jtdLosses.put(securityId, -signedJtd));
        return new BookMeasures(positionMeasures, securityNames, jtdLosses, igCs01, hyCs01, grossNotional, seenPositions.size());
    }

    private String largestJtdName(List<BookPosition> positions) {
        return jtdByName(positions).entrySet().stream()
                .min(Map.Entry.<String, Double>comparingByValue().thenComparing(Map.Entry::getKey))
                .orElseThrow().getKey();
    }

    private Map<String, Double> jtdByName(List<BookPosition> positions) {
        return positions.stream().collect(java.util.stream.Collectors.groupingBy(BookPosition::securityId,
                TreeMap::new, java.util.stream.Collectors.summingDouble(
                        p -> pricer.jtd(p.baseCurve(), p.position()))));
    }

    private List<BookPosition> positions(LocalDate asOf, String book) {
        List<RawPosition> raw = jdbc.sql("""
                SELECT p.position_id, p.security_id, p.side, p.notional, p.coupon_bp,
                       s.name, s.rating, q.tenor_years, q.spread_bp
                FROM position p
                JOIN LATERAL security_as_of(p.security_id, :asOf, now()) s ON true
                JOIN cds_quote q ON q.security_id = p.security_id AND q.as_of = :asOf
                WHERE p.book = :book AND p.as_of = :asOf
                ORDER BY p.position_id, q.tenor_years
                """).param("asOf", asOf).param("book", book)
                .query((rs, n) -> new RawPosition(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getDouble(4), rs.getDouble(5), rs.getString(6), rs.getString(7),
                        rs.getDouble(8), rs.getDouble(9))).list();
        Map<String, List<RawPosition>> grouped = new TreeMap<>();
        raw.forEach(p -> grouped.computeIfAbsent(p.securityId(), k -> new ArrayList<>()).add(p));
        List<BookPosition> positions = new ArrayList<>();
        for (List<RawPosition> group : grouped.values()) {
            RawPosition first = group.get(0);
            String bucket = bucket(first.rating());
            List<CdsQuote> quotes = group.stream().map(p -> new CdsQuote(p.tenor(), p.spreadBp() / 10000.0)).toList();
            HazardCurve curve = pricer.curve(quotes);
            for (RawPosition p : group) {
                CdsPosition position = new CdsPosition("BUYER".equals(p.side()) ? CdsSide.BUYER : CdsSide.SELLER,
                        p.notional(), p.couponBp() / 10000.0, p.tenor());
                positions.add(new BookPosition(p.positionId(), p.securityId(), p.securityName(), bucket,
                        quotes, position, curve, pricer.mtm(curve, position), pricer.cs01Bucketed(quotes, position)));
            }
        }
        positions.sort(Comparator.comparing(BookPosition::positionId));
        return positions;
    }

    private List<Scenario> scenarios(LocalDate asOf, int requiredChanges) {
        Map<String, Map<LocalDate, Double>> levels = new LinkedHashMap<>();
        for (String bucket : BUCKETS) {
            String series = SERIES.get(bucket);
            List<Level> rows = jdbc.sql("SELECT date, oas_bp FROM spread_history WHERE series_id = :series AND date <= :asOf ORDER BY date DESC LIMIT :limit")
                    .param("series", series).param("asOf", asOf).param("limit", requiredChanges + 1)
                    .query((rs, n) -> new Level(rs.getDate(1).toLocalDate(), rs.getDouble(2))).list();
            Map<LocalDate, Double> byDate = new TreeMap<>();
            rows.forEach(row -> byDate.put(row.date(), row.oasBp()));
            levels.put(bucket, byDate);
        }
        Map<LocalDate, Map<String, Double>> common = new TreeMap<>();
        levels.forEach((bucket, series) -> series.forEach((date, value) -> common.computeIfAbsent(date, d -> new TreeMap<>()).put(bucket, value)));
        List<LocalDate> allDates = new ArrayList<>(common.keySet());
        if (allDates.size() < requiredChanges + 1) {
            throw new IllegalStateException("insufficient history: found " + Math.max(0, allDates.size() - 1)
                    + " common changes, need " + requiredChanges);
        }
        List<LocalDate> dates = allDates.subList(allDates.size() - requiredChanges - 1, allDates.size());
        for (LocalDate date : dates) {
            for (String bucket : BUCKETS) {
                if (!levels.get(bucket).containsKey(date)) throw new IllegalStateException("missing history series " + SERIES.get(bucket) + " on " + date);
            }
        }
        List<Scenario> out = new ArrayList<>(requiredChanges);
        for (int i = 1; i < dates.size(); i++) {
            LocalDate date = dates.get(i);
            Map<String, Double> shocks = new TreeMap<>();
            for (String bucket : BUCKETS) shocks.put(bucket, common.get(date).get(bucket) - common.get(dates.get(i - 1)).get(bucket));
            out.add(new Scenario(date, shocks));
        }
        return out;
    }

    private static double[] tail(double[] values, int skipTail, int length) {
        double[] result = new double[length];
        System.arraycopy(values, values.length - skipTail - length, result, 0, length);
        return result;
    }

    private static String bucket(String rating) {
        return switch (rating) {
            case "AAA", "AA" -> "AA";
            case "A" -> "A";
            case "BBB" -> "BBB";
            case "BB" -> "BB";
            case "B" -> "B";
            default -> "CCC";
        };
    }

    private static double stressShift(String id, String bucket) {
        boolean ig = List.of("AA", "A", "BBB").contains(bucket);
        return switch (id) {
            case "IG100_HY300" -> ig ? 100.0 : 300.0;
            case "DECOMP_IG25_HY250" -> ig ? 25.0 : 250.0;
            default -> throw new IllegalArgumentException("unknown stress scenario: " + id);
        };
    }

    private void add(List<RunResult> out, String positionId, String measure, String bucket, double value) {
        out.add(new RunResult(positionId, measure, bucket, value, MeasureUnits.unitFor(measure, currency)));
    }

    record PositionMeasure(String positionId, String securityId, String securityName, String bucket, double tenorYears,
                           double cs01, double jtdLoss, double notional) {}
    record BookMeasures(List<PositionMeasure> positions, Map<String, String> securityNames,
                        Map<String, Double> jtdLossesByName, double igCs01, double hyCs01,
                        double grossNotional, int positionCount) {}
    private record RawPosition(String positionId, String securityId, String side, double notional,
                               double couponBp, String securityName, String rating, double tenor, double spreadBp) {}
    private record BookPosition(String positionId, String securityId, String securityName, String bucket, List<CdsQuote> quotes,
                                CdsPosition position, HazardCurve baseCurve, double baseMtm,
                                Map<Double, Double> cs01) {}
    private record Level(LocalDate date, double oasBp) {}
    private record Scenario(LocalDate date, Map<String, Double> shocksBp) {}
    private record Daily(LocalDate date, double loss, double sensitivityLoss, Map<String, Double> bucketPnl) {}
}
