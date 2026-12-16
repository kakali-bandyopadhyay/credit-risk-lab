package dev.creditrisklab.core.clo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class DealFactoryTest {
    @Test
    void toyYamlLoadsWithExpectedTerms() {
        try (InputStream in = getClass().getResourceAsStream("/toy_deal.yaml")) {
            Deal deal = DealFactory.fromYaml(in);
            assertEquals("TOY-K2", deal.name());
            assertEquals(5, deal.pool().size());
            assertEquals(3, deal.notes().size());
            assertEquals(1.30, deal.notes().getFirst().ocTrigger());
            assertEquals(4, deal.maturityQuarters());
            assertEquals(WaterfallPropertyTest.toyDeal(), deal);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void scenarioYamlLoadsAllThreeScenarios() {
        var s = DealFactory.scenariosFromYaml(getClass().getResourceAsStream("/clo/scenarios.yaml"));
        assertEquals(3, s.size());
        assertEquals(new Scenario("base", new CdrDefaults(0.02), 0.15, 0.65), s.get("base"));
        assertEquals(new Scenario("stress", new CdrDefaults(0.06), 0.10, 0.50), s.get("stress"));
        assertEquals(new Scenario("severe", new CdrDefaults(0.10), 0.05, 0.40), s.get("severe"));
    }

    @Test
    void missingParNamesItsField() {
        String yaml = "name: bad\nrate3m: 0.04\nseniorFeeRate: 0.0015\ncccLimit: 0.075\n"
                + "cccPrice: 0.7\nequityPar: \"1.00\"\nnotes: [{name: A, spread: 0.01}]\n"
                + "pool: [{id: L1, par: \"1.00\", rating: B, spread: 0.01, maturityQuarter: 1}]\n";
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> DealFactory.fromYaml(input(yaml)));
        assertTrue(error.getMessage().contains("notes[0].par"));
    }

    @Test
    void safeConstructorRejectsJavaTypeTags() {
        String yaml = "!!javax.script.ScriptEngineManager []";
        assertThrows(RuntimeException.class, () -> DealFactory.fromYaml(input(yaml)));
    }

    private static InputStream input(String yaml) {
        return new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8));
    }
}
