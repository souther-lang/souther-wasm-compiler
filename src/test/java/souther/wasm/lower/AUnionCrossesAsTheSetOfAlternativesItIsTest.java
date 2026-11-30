package souther.wasm.lower;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import souther.wasm.Compiled;
import souther.wasm.Running;

/**
 * A behavior answering alternatives nobody named together.
 *
 * <p>How a set of alternatives crosses depends on what its members carry. Where every one of them
 * carries nothing but which it is, the value written is the name itself; where any carries
 * something of its own, the name stands beside it under a key. That is the language's rule and not
 * this backend's, so a set is one document whichever backend wrote it.
 */
class AUnionCrossesAsTheSetOfAlternativesItIsTest {

    private static final String AMOUNTS = """
            module counting

            data Amount = { n: Int }

            data Missing

            behavior amountOf : (n: Int) -> Amount | Missing

            let amountOf (n) = if n > 0 then Amount { n = n } else Missing
            """;

    @Test
    void writesTheNameBesideWhatAnAlternativeCarries() {
        Running module = compiled(AMOUNTS);

        assertThat(module.answerOf("counting.amountOf", "[3]"))
                .isEqualTo("{\"value\":{\"type\":\"Amount\",\"n\":3}}");
        assertThat(module.answerOf("counting.amountOf", "[0]"))
                .isEqualTo("{\"value\":{\"type\":\"Missing\"}}");
    }

    @Test
    void writesTheNameAloneWhereNoAlternativeCarriesAnything() {
        Running module = compiled("""
                module lighting

                data Red

                data Green

                data Signal = Red | Green

                behavior nextAfter : (s: Signal) -> Red | Green

                let nextAfter (s) = match s with
                    | Red -> Green
                    | Green -> Red
                """);

        assertThat(module.answerOf("lighting.nextAfter", "[\"Red\"]"))
                .isEqualTo("{\"value\":\"Green\"}");
        assertThat(module.answerOf("lighting.nextAfter", "[\"Green\"]"))
                .isEqualTo("{\"value\":\"Red\"}");
    }

    private static final String WITH_A_SUM = """
            module signals

            data Red
            data Green
            data Signal = Red | Green
            data Missing
            data Amount = { n: Int }

            behavior units : (n: Int) -> Signal | Missing
            let units (n) = if n > 1 then Red else if n > 0 then Green else Missing

            behavior mixed : (n: Int) -> Signal | Amount
            let mixed (n) = if n > 1 then Red else Amount { n = n }

            behavior named : (n: Int) -> String
            let named (n) = match units(n) with
                | Red -> "red"
                | Green -> "green"
                | Missing -> "missing"
            """;

    /**
     * A member that is itself a sum is its cases: a value of the set is one of them and says
     * which, so the set is made of the leaves, and is a bare tag where every leaf is a unit.
     */
    @Test
    void aSumAmongTheMembersIsItsCases() {
        Running module = compiled(WITH_A_SUM);

        assertThat(module.answerOf("signals.units", "[2]")).isEqualTo("{\"value\":\"Red\"}");
        assertThat(module.answerOf("signals.units", "[0]")).isEqualTo("{\"value\":\"Missing\"}");
        assertThat(module.answerOf("signals.mixed", "[2]"))
                .isEqualTo("{\"value\":{\"type\":\"Red\"}}");
        assertThat(module.answerOf("signals.mixed", "[0]"))
                .isEqualTo("{\"value\":{\"type\":\"Amount\",\"n\":0}}");
        assertThat(module.answerOf("signals.named", "[1]")).isEqualTo("{\"value\":\"green\"}");
    }

    @Test
    void takesTheArmAnAlternativeIs() {
        Running module = compiled("""
                module counting

                data Amount = { n: Int }

                data Missing

                behavior amountOf : (n: Int) -> Amount | Missing

                let amountOf (n) = if n > 0 then Amount { n = n } else Missing

                behavior orZero : (n: Int) -> Int

                let orZero (n) = match amountOf(n) with
                    | Amount as a -> a.n
                    | Missing -> 0
                """);

        assertThat(module.answerOf("counting.orZero", "[3]")).isEqualTo("{\"value\":3}");
        assertThat(module.answerOf("counting.orZero", "[0]")).isEqualTo("{\"value\":0}");
    }

    @Test
    void saysSoWhereTheNameIsNoAlternativeTheSetOffers() {
        Running module = compiled(AMOUNTS);

        assertThat(module.answerOf("counting.amountOf", "[1]")).contains("\"value\"");
        Running lights = compiled("""
                module lighting

                data Red

                data Green

                data Signal = Red | Green

                behavior same : (s: Signal) -> Signal

                let same (s) = s
                """);

        assertThat(lights.answerOf("lighting.same", "[\"Amber\"]"))
                .contains("\"code\":\"not_allowed\"",
                        "\"meta\":{\"allowed\":[\"Green\",\"Red\"],\"actual\":\"Amber\"}");
        assertThat(lights.answerOf("lighting.same", "[7]"))
                .contains("\"code\":\"type_mismatch\"", "\"expected\":\"string\"");
    }

    private static Running compiled(String... sources) {
        return Running.linked(Compiled.module(Compiled.program(List.of(sources))));
    }
}
