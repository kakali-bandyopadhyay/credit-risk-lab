package dev.creditrisklab.core.cds;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reader for {@code fixtures/k1_expected.csv}, the Excel oracle for the CDS fixtures.
 *
 * <p>The file is exposed to tests through the test-resource entry in {@code crl-core/pom.xml},
 * which points at the repository {@code fixtures} folder - there is one copy of the oracle,
 * not a duplicate inside {@code src/test/resources}. Rows are keyed by
 * {@code (case, quantity, tenor)}; {@code expected} is either a full-precision number or the
 * text {@code LOW}/{@code HIGH} for an exception row, and {@code tolerance} is empty on those
 * rows.</p>
 */
final class K1Fixture {

    private static final String RESOURCE = "/k1_expected.csv";
    private static final K1Fixture INSTANCE = new K1Fixture(readRows());

    static K1Fixture get() {
        return INSTANCE;
    }

    private final Map<Key, Row> rows;

    private K1Fixture(Map<Key, Row> rows) {
        this.rows = rows;
    }

    Row row(String code, String quantity, double tenor) {
        Row row = rows.get(new Key(code, quantity, tenor));
        if (row == null) {
            throw new AssertionError("no row " + code + "/" + quantity + "/" + tenor + "Y in "
                    + RESOURCE);
        }
        return row;
    }

    double value(String code, String quantity, double tenor) {
        Row row = row(code, quantity, tenor);
        if (!row.isNumeric()) {
            throw new AssertionError(code + "/" + quantity + "/" + tenor + "Y is not numeric: "
                    + row.expectedText());
        }
        return row.value();
    }

    double tolerance(String code, String quantity, double tenor) {
        return row(code, quantity, tenor).toleranceValue();
    }

    String text(String code, String quantity, double tenor) {
        return row(code, quantity, tenor).expectedText();
    }

    /** One CSV data row. */
    record Row(String code, String quantity, double tenor, String expectedText,
               String toleranceText) {

        boolean isNumeric() {
            try {
                value();
                return true;
            } catch (NumberFormatException e) {
                return false;
            }
        }

        double value() {
            return Double.parseDouble(expectedText);
        }

        double toleranceValue() {
            return Double.parseDouble(toleranceText);
        }
    }

    private record Key(String code, String quantity, double tenor) {
    }

    private static Map<Key, Row> readRows() {
        Map<Key, Row> rows = new LinkedHashMap<>();
        try (InputStream in = K1Fixture.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("fixture " + RESOURCE + " is not on the test classpath;"
                        + " check the testResources entry in crl-core/pom.xml");
            }
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            boolean header = true;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                if (header) {
                    header = false;
                    continue;
                }
                String[] cells = line.split(",", -1);
                if (cells.length < 5) {
                    continue;
                }
                Row row = new Row(cells[0].trim(), cells[1].trim(),
                        Double.parseDouble(cells[2].trim()), cells[3].trim(), cells[4].trim());
                rows.put(new Key(row.code(), row.quantity(), row.tenor()), row);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + RESOURCE, e);
        }
        return rows;
    }
}
