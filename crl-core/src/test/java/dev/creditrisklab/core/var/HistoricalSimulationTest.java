package dev.creditrisklab.core.var;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class HistoricalSimulationTest {
    @Test
    void usesCeilingTailCountsAndDescendingOrderStatistics() {
        double[] losses = new double[500];
        for (int i = 0; i < losses.length; i++) losses[i] = i + 1;
        assertEquals(5, HistoricalSimulation.tailCount(500, .99));
        assertEquals(13, HistoricalSimulation.tailCount(500, .975));
        assertEquals(496, HistoricalSimulation.valueAtRisk(losses, .99));
        assertEquals(498, HistoricalSimulation.expectedShortfall(losses, .99));
        assertEquals(494, HistoricalSimulation.expectedShortfall(losses, .975));
    }

    @Test
    void handlesTiesAndAllEqualLosses() {
        double[] tied = new double[500];
        for (int i = 0; i < tied.length; i++) tied[i] = i >= 490 ? 500 : i;
        assertEquals(500, HistoricalSimulation.valueAtRisk(tied, .99));
        double[] same = new double[500];
        java.util.Arrays.fill(same, 42.0);
        assertEquals(42.0, HistoricalSimulation.valueAtRisk(same, .99));
        assertEquals(42.0, HistoricalSimulation.expectedShortfall(same, .975));
    }

    @Test
    void kupiecMatchesHandValuesAtBoundaryAndTrafficLightEdges() {
        assertEquals(5.025167926750726, HistoricalSimulation.kupiecLikelihoodRatio(0, 250, .01), 1e-12);
        assertEquals(.10843521623680275, HistoricalSimulation.kupiecLikelihoodRatio(2, 250, .01), 1e-12);
        assertEquals(1.956809788230629, HistoricalSimulation.kupiecLikelihoodRatio(5, 250, .01), 1e-12);
        assertEquals(12.955491062356032, HistoricalSimulation.kupiecLikelihoodRatio(10, 250, .01), 1e-12);
        assertEquals(0, HistoricalSimulation.trafficLight(4));
        assertEquals(1, HistoricalSimulation.trafficLight(5));
        assertEquals(1, HistoricalSimulation.trafficLight(9));
        assertEquals(2, HistoricalSimulation.trafficLight(10));
    }

    @Test
    void rejectsInvalidInputs() {
        assertThrows(IllegalArgumentException.class, () -> HistoricalSimulation.valueAtRisk(new double[0], .99));
    }
}
