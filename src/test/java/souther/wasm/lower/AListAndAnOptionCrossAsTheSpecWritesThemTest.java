package souther.wasm.lower;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import souther.wasm.Compiled;
import souther.wasm.Running;

/**
 * A list as an array, and an option as absence written the way its place writes it.
 *
 * <p>Which way absence is written depends on whether there is a key to be missing. In a field
 * there is one, and leaving it out is what absence is; in a list, a map's value or an answer there
 * is not, and there absence is {@code null}.
 */
class AListAndAnOptionCrossAsTheSpecWritesThemTest {

    @Test
    void carriesAListAsAnArrayInTheOrderItHoldsIt() {
        Running module = compiled("""
                module counting

                behavior same : (xs: List<Int>) -> List<Int>

                let same (xs) = xs
                """);

        assertThat(module.answerOf("counting.same", "[[3, 1, 2]]"))
                .isEqualTo("{\"value\":[3,1,2]}");
        assertThat(module.answerOf("counting.same", "[[]]")).isEqualTo("{\"value\":[]}");
    }

    @Test
    void saysWhichPlaceOfAListItRefused() {
        Running module = compiled("""
                module counting

                behavior same : (xs: List<Int>) -> List<Int>

                let same (xs) = xs
                """);

        String answer = module.answerOf("counting.same", "[[1, \"two\", 3]]");

        assertThat(answer).contains("\"path\":\"/0/1\"", "\"code\":\"type_mismatch\"");
    }

    @Test
    void readsAListOfShapes() {
        Running module = compiled("""
                module drawing

                data Point = { x: Int, y: Int }

                behavior same : (ps: List<Point>) -> List<Point>

                let same (ps) = ps
                """);

        assertThat(module.answerOf("drawing.same", "[[{\"x\": 1, \"y\": 2}]]"))
                .isEqualTo("{\"value\":[{\"x\":1,\"y\":2}]}");
    }

    @Test
    void writesAnAbsentFieldByLeavingItsKeyOut() {
        Running module = compiled("""
                module naming

                data Person = { name: String, nickname: String? }

                behavior same : (p: Person) -> Person

                let same (p) = p
                """);

        assertThat(module.answerOf("naming.same", "[{\"name\": \"a\"}]"))
                .isEqualTo("{\"value\":{\"name\":\"a\"}}");
        assertThat(module.answerOf("naming.same", "[{\"name\": \"a\", \"nickname\": \"b\"}]"))
                .isEqualTo("{\"value\":{\"name\":\"a\",\"nickname\":\"b\"}}");
    }

    @Test
    void writesAbsenceAsNullWhereThereIsNoKeyToLeaveOut() {
        Running module = compiled("""
                module naming

                data Names = { all: List<Option<String>> }

                behavior same : (n: Names) -> Names

                let same (n) = n
                """);

        assertThat(module.answerOf("naming.same", "[{\"all\": [\"a\", null]}]"))
                .isEqualTo("{\"value\":{\"all\":[\"a\",null]}}");
    }

    @Test
    void readsANullFieldAsAbsentJustAsAMissingKeyIs() {
        Running module = compiled("""
                module naming

                data Person = { name: String, nickname: String? }

                behavior same : (p: Person) -> Person

                let same (p) = p
                """);

        assertThat(module.answerOf("naming.same", "[{\"name\": \"a\", \"nickname\": null}]"))
                .isEqualTo("{\"value\":{\"name\":\"a\"}}");
    }

    @Test
    void saysSoWhereWhatWasWrittenIsNotAnArray() {
        Running module = compiled("""
                module counting

                behavior same : (xs: List<Int>) -> List<Int>

                let same (xs) = xs
                """);

        assertThat(module.answerOf("counting.same", "[7]"))
                .contains("\"expected\":\"array\"", "\"actual\":\"number\"");
    }

    private static Running compiled(String... sources) {
        return Running.linked(Compiled.module(Compiled.program(List.of(sources))));
    }
}
