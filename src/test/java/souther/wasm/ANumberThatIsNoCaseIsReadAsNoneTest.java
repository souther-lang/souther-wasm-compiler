package souther.wasm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import souther.compiler.program.CheckedProgram;
import souther.wasm.link.Component;
import souther.wasm.link.TypedOffering;
import souther.wasm.link.WitType;

/**
 * {@link CanonicalValues} reads a value only where the number that says which case it is is one of
 * its type's: a module that wrote any other is not taken for one that wrote the case left over.
 *
 * <p>Each value is one the module answered, read as it was laid out, and then with the byte that
 * says its case written over.
 */
class ANumberThatIsNoCaseIsReadAsNoneTest {

    private static final CheckedProgram PROGRAM = Compiled.program(List.of("""
            module cased

            data Held = { value: Int? }
            data Flag = { on: Bool }
            data Small = { n: Int }
            data Large = { n: Int }
            data Size = Small | Large
            data Red
            data Green
            data Colour = Red | Green

            behavior held : (n: Int) -> Held constructs Held
            let held (n) = Held { value = if n > 0 then Some(n) else None }

            behavior flagged : (n: Int) -> Flag constructs Flag
            let flagged (n) = Flag { on = n > 0 }

            behavior sized : (n: Int) -> Size constructs Small, Large
            let sized (n) = if n > 0 then Large { n = n } else Small { n = n }

            behavior coloured : (n: Int) -> Colour
            let coloured (n) = if n > 0 then Green else Red
            """));

    private static final Map<String, String> NAMES = Map.of("value", "value", "on", "on", "n", "n",
            "small", "Small", "large", "Large", "red", "Red", "green", "Green");

    private final TypedOffering offering = Compiled.typed(PROGRAM).build().offering();
    private final CanonicalValues values = new CanonicalValues(offering, NAMES);
    private final Running running = Running.linked(Compiled.typedCore(PROGRAM));

    private int called(String behavior, long n) {
        return (int) running.callWith(Component.Lifted.typed("cased." + behavior), n)[0];
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '`', delimiter = '|', value = {
        "held     | {}                      | {\"value\":1}",
        "flagged  | {\"on\":false}          | {\"on\":true}",
        "sized    | {\"type\":\"Small\",\"n\":0} | {\"type\":\"Large\",\"n\":1}",
        "coloured | \"Red\"                 | \"Green\"",
    })
    void aValueIsReadOnlyByACaseOfItsType(String behavior, String first, String second) {
        TypedOffering.Function function = offering.behaviors().get("cased").get(behavior);
        WitType answers = function.answers();
        int payload = values.abi().payloadOffset(function.refusing());

        assertThat(values.read(running.instance(), answers, called(behavior, 0) + payload))
                .isEqualTo(first);
        int at = called(behavior, 1) + payload;
        assertThat(values.read(running.instance(), answers, at)).isEqualTo(second);

        for (int wrong : new int[] {2, 255}) {
            running.write(at, new byte[] {(byte) wrong});
            assertThatThrownBy(() -> values.read(running.instance(), answers, at))
                    .isInstanceOf(AssertionError.class);
        }
    }

    @Test
    void aResultIsReadOnlyByItsOkOrItsErr() {
        WitType refusing = offering.behaviors().get("cased").get("held").refusing();
        int area = called("held", 1);
        assertThat(values.endedAt(running.instance(), refusing, area)).isNull();

        for (int wrong : new int[] {2, 255}) {
            running.write(area, new byte[] {(byte) wrong});
            assertThatThrownBy(() -> values.endedAt(running.instance(), refusing, area))
                    .isInstanceOf(AssertionError.class);
        }
    }
}
