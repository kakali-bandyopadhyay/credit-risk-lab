package dev.creditrisklab.core.math;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.function.DoubleUnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Both finders must solve the same bracket to 1e-12 and reject a bracket without a sign change. */
class RootFinderTest {

    private static final double SQRT_2 = Math.sqrt(2.0);
    private static final double TOLERANCE = 1e-12;
    private static final DoubleUnaryOperator SQUARE_MINUS_TWO = x -> x * x - 2.0;

    static Stream<Arguments> finders() {
        return Stream.of(
                Arguments.of("Bisection", new Bisection()),
                Arguments.of("Brent", new Brent()));
    }

    @ParameterizedTest(name = "{0} finds sqrt(2) on [0, 2] to 1e-12")
    @MethodSource("finders")
    void findsSquareRootOfTwo(String name, RootFinder finder) {
        double root = finder.solve(SQUARE_MINUS_TWO, 0.0, 2.0);

        assertEquals(SQRT_2, root, TOLERANCE);
    }

    @ParameterizedTest(name = "{0} throws NoBracketException on [2, 3]")
    @MethodSource("finders")
    void rejectsBracketWithoutSignChange(String name, RootFinder finder) {
        assertThrows(NoBracketException.class,
                () -> finder.solve(SQUARE_MINUS_TWO, 2.0, 3.0));
    }

    @Test
    void throwsNonConvergenceWhenTheIterationBudgetIsExhausted() {
        // x^3 - 2 on [0, 2]: three steps cannot close the bracket to 1e-12.
        DoubleUnaryOperator cubic = x -> x * x * x - 2.0;

        NonConvergenceException brent = assertThrows(NonConvergenceException.class,
                () -> new Brent(3).solve(cubic, 0.0, 2.0));
        assertEquals(3, brent.iterations());

        assertThrows(NonConvergenceException.class,
                () -> new Bisection(3).solve(cubic, 0.0, 2.0));
    }

    @Test
    void rejectsNonPositiveIterationBudget() {
        assertThrows(IllegalArgumentException.class, () -> new Brent(0));
        assertThrows(IllegalArgumentException.class, () -> new Bisection(0));
    }
}
