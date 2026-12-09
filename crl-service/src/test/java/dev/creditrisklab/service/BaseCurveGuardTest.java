package dev.creditrisklab.service;

import dev.creditrisklab.core.cds.CdsBootstrapper;
import dev.creditrisklab.core.cds.CdsQuote;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BaseCurveGuardTest {
    @Test
    void all125SeededBaseCurvesBootstrapBelowHazardCap() throws Exception {
        var stream = getClass().getResourceAsStream("/base_curves.csv");
        assertThat(stream).as("generated fixed-seed base curves test resource").isNotNull();
        double maximum = 0.0;
        int curveCount = 0;
        try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line = reader.readLine();
            while ((line = reader.readLine()) != null) {
                String[] cells = line.split(",", -1);
                List<CdsQuote> quotes = new ArrayList<>();
                for (int i = 0; i < 5; i++) {
                    quotes.add(new CdsQuote(new double[]{1, 3, 5, 7, 10}[i], Double.parseDouble(cells[5 + i]) / 10_000.0));
                }
                var curve = new CdsBootstrapper().bootstrap(quotes, 0.04, 0.40);
                for (double hazard : curve.hazards()) maximum = Math.max(maximum, hazard);
                curveCount++;
            }
        }
        System.out.printf("base curve guard: %d curves; max lambda=%.8f%n", curveCount, maximum);
        assertThat(curveCount).isEqualTo(125);
        assertThat(maximum).isLessThan(5.0);
    }

}
