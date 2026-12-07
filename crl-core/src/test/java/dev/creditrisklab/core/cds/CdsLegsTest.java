package dev.creditrisklab.core.cds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Oracle test for the two pricing legs: the C1 rows of {@code k1_expected.csv} come from
 * the Excel fixture (sheet C1: {@code lambda_1 = 0.02} typed by hand, no Goal Seek), so
 * Java must reproduce them to 1e-10.
 *
 * <p>The fixture is read from the repository {@code fixtures} folder through the test
 * resources configured in {@code crl-core/pom.xml}; there is one copy, not a duplicate.</p>
 */
class CdsLegsTest {

    private static final String FIXTURE = "/k1_expected.csv";
    private static final double RATE = 0.04;
    private static final double RECOVERY = 0.4;
    private static final double TENOR_1Y = 1.0;

    /** Sheet C1: 1Y bucket hazard 0.02 typed, all later buckets zero. */
    private static final HazardCurve C1_CURVE = HazardCurve.of(
            new double[] {1.0, 3.0, 5.0, 7.0, 10.0},
            new double[] {0.02, 0.0, 0.0, 0.0, 0.0});

    private static final Map<String, Expected> C1_ROWS = readC1Rows();

    @Test
    void rpv01MatchesTheExcelSheet() {
        Expected row = require("rpv01");

        assertEquals(row.value(), CdsLegs.rpv01(C1_CURVE, TENOR_1Y, RATE),
                row.tolerance(), "C1 RPV01(1Y)");
    }

    @Test
    void protectionMatchesTheExcelSheet() {
        Expected row = require("protection");

        assertEquals(row.value(), CdsLegs.protection(C1_CURVE, TENOR_1Y, RATE, RECOVERY),
                row.tolerance(), "C1 protection(1Y)");
    }

    @Test
    void parSpreadMatchesTheExcelSheet() {
        Expected row = require("par");
        double par = CdsLegs.protection(C1_CURVE, TENOR_1Y, RATE, RECOVERY)
                / CdsLegs.rpv01(C1_CURVE, TENOR_1Y, RATE);

        assertEquals(row.value(), par, row.tolerance(), "C1 par(1Y)");
    }

    @Test
    void c1ToleranceIsTheDocumentedOne() {
        for (String quantity : new String[] {"rpv01", "protection", "par"}) {
            assertEquals(1e-10, require(quantity).tolerance(), 0.0,
                    "C1 " + quantity + " tolerance in " + FIXTURE);
        }
    }

    private static Expected require(String quantity) {
        Expected row = C1_ROWS.get(quantity);
        assertNotNull(row, "C1 " + quantity + " row missing from " + FIXTURE);
        return row;
    }

    private static Map<String, Expected> readC1Rows() {
        Map<String, Expected> rows = new HashMap<>();
        try (InputStream in = CdsLegsTest.class.getResourceAsStream(FIXTURE)) {
            if (in == null) {
                throw new IllegalStateException("fixture " + FIXTURE + " is not on the test classpath;"
                        + " check the testResources entry in crl-core/pom.xml");
            }
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8));
            reader.readLine(); // header: case,quantity,tenor,expected,tolerance
            String line;
            while ((line = reader.readLine()) != null) {
                String[] cells = line.split(",", -1);
                if (cells.length < 5) {
                    continue;
                }
                if (!"C1".equals(cells[0].trim()) || !"1".equals(cells[2].trim())) {
                    continue;
                }
                rows.put(cells[1].trim(), new Expected(
                        Double.parseDouble(cells[3].trim()),
                        Double.parseDouble(cells[4].trim())));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + FIXTURE, e);
        }
        return rows;
    }

    private record Expected(double value, double tolerance) {
    }
}
