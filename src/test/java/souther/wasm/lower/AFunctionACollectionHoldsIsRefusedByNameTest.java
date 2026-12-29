package souther.wasm.lower;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import souther.compiler.program.CheckedProgram;
import souther.wasm.Compiled;

/**
 * A list or a map that holds functions is what this backend does not write yet, and a program with
 * one is refused as that and by the function's type, which the README lists. A function an
 * optional or a tuple holds is written: {@code conformance/behaviors/forms.json} runs those.
 */
class AFunctionACollectionHoldsIsRefusedByNameTest {

    private static CheckedProgram answering(String body) {
        return Compiled.program(List.of("""
                module held

                let inc (n: Int): Int = n + 1

                behavior f : (n: Int) -> Int
                let f (n) = %s
                """.formatted(body)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "List.sum(List.map(h -> h(n), [ inc ]))",
        "List.sum(List.filterMap(o -> Option.map(h -> h(n), o), [ Some(inc), None ]))",
        "{ let ps: List<((Int) -> Int, Int)> = [ (inc, n) ] List.length(ps) }",
        "{ let hs: List<List<(Int) -> Int>> = [ [ inc ] ] List.length(hs) }",
        "match Map.get(1, Map.insert(1, inc, Map.empty)) with | Some h -> h(n) | None -> 0",
    })
    void aCollectionOfThemIsRefused(String body) {
        CheckedProgram program = answering(body);

        assertThatThrownBy(() -> Compiled.module(program))
                .isInstanceOf(NotLowered.class)
                .hasMessageContaining("FnOf[params=[INT], result=INT]");
    }

    @Test
    void oneHeldInAnOptionalIsWritten() {
        assertThat(Compiled.module(answering(
                "match (if n > 0 then Some(inc) else None) with | Some h -> h(n) | None -> 0")))
                .isNotEmpty();
    }
}
