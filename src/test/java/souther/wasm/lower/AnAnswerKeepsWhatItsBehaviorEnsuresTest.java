package souther.wasm.lower;

import static org.assertj.core.api.Assertions.assertThat;

import com.dylibso.chicory.runtime.HostFunction;
import com.dylibso.chicory.runtime.ImportValues;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.wasm.ChicoryException;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.types.ValType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import souther.compiler.abort.AbortKind;
import souther.wasm.Compiled;
import souther.wasm.abi.FailureCause;
import souther.wasm.abi.FailureRecord;
import souther.wasm.abi.RuntimeAbi;
import souther.wasm.abi.WasmFault;

/**
 * What a behavior declares of its answer with {@code ensures} is held of every answer it gives,
 * whichever way the answer comes about and whichever way it is asked for.
 *
 * <p>An answer that keeps it is answered; one that does not ends the call as
 * {@link AbortKind#ENSURES_NOT_HELD}. Each ending here stands beside a run of the same module
 * that answers, so what ends it is the answer and not the module.
 *
 * <p>The answers that break a rule come from a host. A body Souther can see breaking its own rule
 * may be refused before it runs, and a host's answer is the one nothing before the run can know.
 */
class AnAnswerKeepsWhatItsBehaviorEnsuresTest {

    private static final String INJECTED = """
            module ensured

            behavior next : (n: Int) -> Int
                ensures larger = value > n

            behavior asked : (n: Int) -> Int depends on next

            let asked (n, next) = next(n) + 0
            """;

    @Test
    void holdsWhatAHostAnswersWhereTheBehaviorIsCalledFromOutside() {
        assertThat(Host.answering(INJECTED, arguments -> "4").answerOf("ensured.next", "[3]"))
                .isEqualTo("{\"value\":4}");
        assertEndedUnheld(Host.answering(INJECTED, arguments -> "3"), "ensured.next", "[3]");
    }

    @Test
    void holdsWhatAHostAnswersWhereABodyCallsTheBehavior() {
        assertThat(Host.answering(INJECTED, arguments -> "4").answerOf("ensured.asked", "[3]"))
                .isEqualTo("{\"value\":4}");
        assertEndedUnheld(Host.answering(INJECTED, arguments -> "2"), "ensured.asked", "[3]");
    }

    @Test
    void holdsAHostsAnswerOnceForEachTimeItIsAskedFor() {
        List<String> asked = new ArrayList<>();
        Host host = Host.answering(INJECTED, arguments -> {
            asked.add(arguments);
            return "9";
        });

        assertThat(host.answerOf("ensured.asked", "[3]")).isEqualTo("{\"value\":9}");
        assertThat(asked).containsExactly("[3]");
    }

    @Test
    void holdsTheTypeOfAHostsAnswerBeforeWhatItEnsures() {
        Host host = Host.answering(INJECTED, arguments -> "\"three\"");

        assertThat(host.endingOf("ensured.next", "[3]").cause())
                .contains(new FailureCause.Wasm(WasmFault.INVALID_HOST_ANSWER));
    }

    @Test
    void answersTheNextCallAfterOneThatEnded() {
        String[] answer = {"1"};
        Host host = Host.answering(INJECTED, arguments -> answer[0]);

        assertEndedUnheld(host, "ensured.next", "[3]");
        answer[0] = "5";

        assertThat(host.answerOf("ensured.next", "[3]")).isEqualTo("{\"value\":5}");
    }

    private static final String BODY = """
            module bodied

            behavior source : (n: Int) -> Int

            behavior raised : (n: Int) -> Int depends on source
                ensures larger = value > n

            let raised (n, source) = source(n)

            behavior twice : (n: Int) -> Int depends on raised

            let twice (n, raised) = raised(n) + raised(n)
            """;

    @Test
    void holdsWhatABodyAnswersWhereTheBehaviorIsCalledFromOutside() {
        assertThat(Host.answering(BODY, arguments -> "4").answerOf("bodied.raised", "[3]"))
                .isEqualTo("{\"value\":4}");
        assertEndedUnheld(Host.answering(BODY, arguments -> "3"), "bodied.raised", "[3]");
    }

    @Test
    void holdsWhatABodyAnswersWhereAnotherBodyCallsIt() {
        assertThat(Host.answering(BODY, arguments -> "4").answerOf("bodied.twice", "[3]"))
                .isEqualTo("{\"value\":8}");
        assertEndedUnheld(Host.answering(BODY, arguments -> "3"), "bodied.twice", "[3]");
    }

    private static final String STAGED = """
            module staged

            data Order   = { total: Int }
            data Priced  = { total: Int }
            data Refused = { total: Int }
            data Shipped = { total: Int }

            behavior priceIt : (o: Order) -> Priced | Refused
                ensures Priced -> value.total > o.total
                ensures Refused -> value.total == o.total

            behavior shipIt : (p: Priced) -> Shipped constructs Shipped

            let shipIt (p) = Shipped { total = p.total + 1 }

            behavior process = priceIt >-> shipIt
            """;

    @Test
    void holdsAStageAHostImplementsBeforeTheNextStageIsOfferedIt() {
        assertThat(Host.answering(STAGED, arguments -> "{\"type\":\"Priced\",\"total\":20}")
                .answerOf("staged.process", "[{\"total\":10}]"))
                .isEqualTo("{\"value\":{\"type\":\"Shipped\",\"total\":21}}");
        assertEndedUnheld(Host.answering(STAGED, arguments -> "{\"type\":\"Priced\",\"total\":5}"),
                "staged.process", "[{\"total\":10}]");
    }

    @Test
    void holdsAStageWhoseAnswerLeavesTheMainLine() {
        assertThat(Host.answering(STAGED, arguments -> "{\"type\":\"Refused\",\"total\":10}")
                .answerOf("staged.process", "[{\"total\":10}]"))
                .isEqualTo("{\"value\":{\"type\":\"Refused\",\"total\":10}}");
        assertEndedUnheld(
                Host.answering(STAGED, arguments -> "{\"type\":\"Refused\",\"total\":11}"),
                "staged.process", "[{\"total\":10}]");
    }

    @Test
    void holdsARuleOnlyOfAnAnswerThatIsItsCase() {
        // A Priced total of 11 breaks the Refused rule, and a Refused total of 20 the Priced one:
        // each is answered, being held only to the rule of its own case.
        assertThat(Host.answering(STAGED, arguments -> "{\"type\":\"Priced\",\"total\":11}")
                .answerOf("staged.priceIt", "[{\"total\":10}]"))
                .isEqualTo("{\"value\":{\"type\":\"Priced\",\"total\":11}}");
        assertEndedUnheld(Host.answering(STAGED, arguments -> "{\"type\":\"Refused\",\"total\":20}"),
                "staged.priceIt", "[{\"total\":10}]");
    }

    private static final String OVERLAPPING = """
            module overlapping

            data Found    = { id: Int }
            data NotFound = { id: Int }
            data Gone     = { id: Int }
            data Errors   = NotFound | Gone

            behavior find : (id: Int) -> Found | Errors
                ensures Found -> value.id == id
                ensures Errors -> id >= 0
                ensures NotFound -> value.id == id
            """;

    @Test
    void holdsEveryRuleAnAnswerIsTheCaseOfAndNotTheFirst() {
        Function<String, Host> answering = answer -> Host.answering(OVERLAPPING, arguments -> answer);

        assertThat(answering.apply("{\"type\":\"NotFound\",\"id\":3}")
                .answerOf("overlapping.find", "[3]"))
                .isEqualTo("{\"value\":{\"type\":\"NotFound\",\"id\":3}}");
        // Keeps the rule of Errors and breaks the one of NotFound, which it is a case of as well.
        assertEndedUnheld(answering.apply("{\"type\":\"NotFound\",\"id\":5}"),
                "overlapping.find", "[3]");
        // And the rule of Errors is held of a NotFound too, not only the one naming it.
        assertEndedUnheld(answering.apply("{\"type\":\"NotFound\",\"id\":-1}"),
                "overlapping.find", "[-1]");
        // A Gone is no NotFound, so the rule of NotFound is not held of it.
        assertThat(answering.apply("{\"type\":\"Gone\",\"id\":5}")
                .answerOf("overlapping.find", "[3]"))
                .isEqualTo("{\"value\":{\"type\":\"Gone\",\"id\":5}}");
        assertEndedUnheld(answering.apply("{\"type\":\"Found\",\"id\":4}"),
                "overlapping.find", "[3]");
    }

    private static final String SEVERAL = """
            module several

            behavior measured : (n: Int) -> Int
                ensures larger = value > n
                ensures near = value < n + 10
            """;

    @Test
    void holdsTheRulesAfterTheFirst() {
        assertThat(Host.answering(SEVERAL, arguments -> "5").answerOf("several.measured", "[3]"))
                .isEqualTo("{\"value\":5}");
        assertEndedUnheld(Host.answering(SEVERAL, arguments -> "20"), "several.measured", "[3]");
    }

    /**
     * A typed compile writes the same entry: the function a typed crossing lifts calls what
     * `reached` holds, and the typed call out is what that entry calls. What is run above is the
     * JSON one; this holds that the typed one is written and is a module.
     */
    @Test
    void writesTheSameEntryWhereTheModuleCrossesTyped() {
        for (String source : List.of(INJECTED, BODY, STAGED, OVERLAPPING, SEVERAL)) {
            byte[] core = Compiled.typedCore(Compiled.program(List.of(source)));

            assertThat(Parser.parse(core).exportSection().exportCount())
                    .describedAs(source.lines().findFirst().orElseThrow()).isPositive();
        }
    }

    private static void assertEndedUnheld(Host host, String export, String arguments) {
        assertThat(host.endingOf(export, arguments).cause())
                .describedAs(export + " " + arguments)
                .contains(new FailureCause.Language(AbortKind.ENSURES_NOT_HELD));
    }

    /** A module with something outside standing behind the behaviors the model did not write. */
    private static final class Host {

        private final Instance instance;

        private Host(Instance instance) {
            this.instance = instance;
        }

        static Host answering(String source, Function<String, String> implementation) {
            byte[] module = Compiled.module(Compiled.program(List.of(source)));
            HostFunction crossing = new HostFunction(
                    RuntimeAbi.IMPORT_MODULE,
                    RuntimeAbi.IMPORT_HOST_CALL,
                    List.of(ValType.I32, ValType.I32, ValType.I32),
                    List.of(ValType.I64),
                    (instance, arguments) -> {
                        String written = new String(
                                instance.memory().readBytes((int) arguments[1], (int) arguments[2]),
                                StandardCharsets.UTF_8);
                        byte[] answer = implementation.apply(written)
                                .getBytes(StandardCharsets.UTF_8);
                        long into = instance.export(RuntimeAbi.ALLOC).apply(answer.length)[0];
                        instance.memory().write((int) into, answer);
                        return new long[] {(into & 0xffff_ffffL) | ((long) answer.length << 32)};
                    });
            return new Host(Instance.builder(Parser.parse(module))
                    .withImportValues(ImportValues.builder().addFunction(crossing).build())
                    .build());
        }

        /** The record of a call that ended rather than answer, with the arena it took handed
         *  back. */
        FailureRecord endingOf(String export, String arguments) {
            int snapshot = (int) instance.export(RuntimeAbi.FAILURE_GENERATION).apply()[0];
            int mark = (int) instance.export(RuntimeAbi.ALLOC_MARK).apply()[0];
            try {
                String answered = answerOf(export, arguments);
                throw new AssertionError(export + " answered " + answered + " rather than ending");
            } catch (ChicoryException trapped) {
                int at = (int) instance.export(RuntimeAbi.FAILURE_ADDR).apply()[0];
                FailureRecord record = FailureRecord.read(ByteBuffer
                        .wrap(instance.memory().readBytes(at, RuntimeAbi.FAILURE_BYTES))
                        .order(ByteOrder.LITTLE_ENDIAN), 0);
                assertThat(record.describesTrapAfter(snapshot)).isTrue();
                instance.export(RuntimeAbi.ALLOC_RESET).apply(mark);
                return record;
            }
        }

        String answerOf(String export, String arguments) {
            byte[] utf8 = arguments.getBytes(StandardCharsets.UTF_8);
            int address = (int) instance.export(RuntimeAbi.ALLOC).apply(utf8.length)[0];
            instance.memory().write(address, utf8);
            long[] answer = instance.export(export).apply(address, utf8.length);
            return new String(
                    instance.memory().readBytes((int) answer[0], (int) answer[1]),
                    StandardCharsets.UTF_8);
        }
    }
}
