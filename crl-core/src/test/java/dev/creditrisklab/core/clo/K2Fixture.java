package dev.creditrisklab.core.clo;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Reads the Excel-authored K2 fixture CSV, one row per expected observable. */
final class K2Fixture {
    private static final String RESOURCE = "/k2_expected.csv";
    private static final K2Fixture INSTANCE = new K2Fixture(readRows());
    private final List<Row> rows;

    private K2Fixture(List<Row> rows) { this.rows = List.copyOf(rows); }

    static K2Fixture get() { return INSTANCE; }

    List<Row> rows(String caseName) {
        List<Row> selected = rows.stream().filter(row -> row.caseName().equals(caseName)).toList();
        if (selected.isEmpty()) throw new AssertionError("no rows for case " + caseName + " in " + RESOURCE);
        return selected;
    }

    record Row(String caseName, int quarter, String item, String expected, String tolerance) { }

    private static List<Row> readRows() {
        List<Row> rows = new ArrayList<>();
        try (InputStream in = K2Fixture.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("fixture " + RESOURCE
                    + " is not on the test classpath; check crl-core/pom.xml");
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                boolean header = true;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) continue;
                    if (header) { header = false; continue; }
                    String[] cells = line.split(",", -1);
                    if (cells.length != 5) throw new IllegalArgumentException("malformed K2 fixture row: " + line);
                    rows.add(new Row(cells[0].trim(), Integer.parseInt(cells[1].trim()),
                            cells[2].trim(), cells[3].trim(), cells[4].trim()));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + RESOURCE, e);
        }
        return rows;
    }
}
