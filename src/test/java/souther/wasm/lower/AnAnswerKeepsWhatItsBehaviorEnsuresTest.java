package souther.wasm.lower;

import static org.assertj.core.api.Assertions.assertThat;

import com.dylibso.chicory.wasm.Parser;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import souther.compiler.abort.AbortKind;
import souther.wasm.Compiled;
import souther.wasm.Running;
import souther.wasm.abi.FailureCause;
import souther.wasm.abi.FailureRecord;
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
        assertThat(answering(INJECTED, arguments -> "4").answerOf("ensured.next", "[3]"))
                .isEqualTo("{\"value\":4}");
        assertEndedUnheld(answering(INJECTED, arguments -> "3"), "ensured.next", "[3]");
    }

    @Test
    void holdsWhatAHostAnswersWhereABodyCallsTheBehavior() {
        assertThat(answering(INJECTED, arguments -> "4").answerOf("ensured.asked", "[3]"))
                .isEqualTo("{\"value\":4}");
        assertEndedUnheld(answering(INJECTED, arguments -> "2"), "ensured.asked", "[3]");
    }

    @Test
    void holdsAHostsAnswerOnceForEachTimeItIsAskedFor() {
        List<String> asked = new ArrayList<>();
        Running host = answering(INJECTED, arguments -> {
            asked.add(arguments);
            return "9";
        });

        assertThat(host.answerOf("ensured.asked", "[3]")).isEqualTo("{\"value\":9}");
        assertThat(asked).containsExactly("[3]");
    }

    @Test
    void holdsTheTypeOfAHostsAnswerBeforeWhatItEnsures() {
        Running host = answering(INJECTED, arguments -> "\"three\"");

        assertThat(host.endingOf("ensured.next", "[3]", FailureRecord::cause))
                .contains(new FailureCause.Wasm(WasmFault.INVALID_HOST_ANSWER));
    }

    @Test
    void answersTheNextCallAfterOneThatEnded() {
        String[] answer = {"1"};
        Running host = answering(INJECTED, arguments -> answer[0]);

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
        assertThat(answering(BODY, arguments -> "4").answerOf("bodied.raised", "[3]"))
                .isEqualTo("{\"value\":4}");
        assertEndedUnheld(answering(BODY, arguments -> "3"), "bodied.raised", "[3]");
    }

    @Test
    void holdsWhatABodyAnswersWhereAnotherBodyCallsIt() {
        assertThat(answering(BODY, arguments -> "4").answerOf("bodied.twice", "[3]"))
                .isEqualTo("{\"value\":8}");
        assertEndedUnheld(answering(BODY, arguments -> "3"), "bodied.twice", "[3]");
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
        assertThat(answering(STAGED, arguments -> "{\"type\":\"Priced\",\"total\":20}")
                .answerOf("staged.process", "[{\"total\":10}]"))
                .isEqualTo("{\"value\":{\"type\":\"Shipped\",\"total\":21}}");
        assertEndedUnheld(answering(STAGED, arguments -> "{\"type\":\"Priced\",\"total\":5}"),
                "staged.process", "[{\"total\":10}]");
    }

    @Test
    void holdsAStageWhoseAnswerLeavesTheMainLine() {
        assertThat(answering(STAGED, arguments -> "{\"type\":\"Refused\",\"total\":10}")
                .answerOf("staged.process", "[{\"total\":10}]"))
                .isEqualTo("{\"value\":{\"type\":\"Refused\",\"total\":10}}");
        assertEndedUnheld(
                answering(STAGED, arguments -> "{\"type\":\"Refused\",\"total\":11}"),
                "staged.process", "[{\"total\":10}]");
    }

    @Test
    void holdsARuleOnlyOfAnAnswerThatIsItsCase() {
        // A Priced total of 11 breaks the Refused rule, and a Refused total of 20 the Priced one:
        // each is answered, being held only to the rule of its own case.
        assertThat(answering(STAGED, arguments -> "{\"type\":\"Priced\",\"total\":11}")
                .answerOf("staged.priceIt", "[{\"total\":10}]"))
                .isEqualTo("{\"value\":{\"type\":\"Priced\",\"total\":11}}");
        assertEndedUnheld(answering(STAGED, arguments -> "{\"type\":\"Refused\",\"total\":20}"),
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

    @ParameterizedTest
    @EnumSource(LeafTelling.class)
    void holdsEveryRuleAnAnswerIsTheCaseOfAndNotTheFirst(LeafTelling telling) {
        Function<String, Running> answering =
                answer -> answering(OVERLAPPING, telling, arguments -> answer);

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
        assertThat(answering(SEVERAL, arguments -> "5").answerOf("several.measured", "[3]"))
                .isEqualTo("{\"value\":5}");
        assertEndedUnheld(answering(SEVERAL, arguments -> "20"), "several.measured", "[3]");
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

    private static void assertEndedUnheld(Running host, String export, String arguments) {
        assertThat(host.endingOf(export, arguments, FailureRecord::cause))
                .describedAs(export + " " + arguments)
                .contains(new FailureCause.Language(AbortKind.ENSURES_NOT_HELD));
    }

    /**
     * Rules past the 31 one word of them says which apply, and an answer of a case no rule is
     * of: the rules of NotFound and of Errors are in the second word, and a Found is held to
     * nothing, where the rule of Found is taken out.
     */
    @ParameterizedTest
    @EnumSource(LeafTelling.class)
    void holdsEveryRuleOfADeclarationOfMoreRulesThanAWordSays(LeafTelling telling) {
        StringBuilder rules = new StringBuilder();
        for (int i = 0; i < 32; i++) {
            rules.append("    ensures r").append(i).append(" = Errors -> id >= ").append(-i)
                    .append('\n');
        }
        String source = OVERLAPPING.replace("    ensures Found -> value.id == id\n",
                rules.toString());
        Function<String, Running> answering =
                answer -> answering(source, telling, arguments -> answer);

        assertThat(answering.apply("{\"type\":\"NotFound\",\"id\":3}")
                .answerOf("overlapping.find", "[3]"))
                .isEqualTo("{\"value\":{\"type\":\"NotFound\",\"id\":3}}");
        assertEndedUnheld(answering.apply("{\"type\":\"NotFound\",\"id\":5}"),
                "overlapping.find", "[3]");
        assertEndedUnheld(answering.apply("{\"type\":\"Gone\",\"id\":5}"),
                "overlapping.find", "[-1]");
        assertThat(answering.apply("{\"type\":\"Found\",\"id\":4}")
                .answerOf("overlapping.find", "[3]"))
                .isEqualTo("{\"value\":{\"type\":\"Found\",\"id\":4}}");
    }

    /** A module with something outside standing behind the behaviors the model did not write. */
    private static Running answering(String source, Function<String, String> implementation) {
        return answering(source, LeafTelling.BY_COST, implementation);
    }

    /** The same, its leaves told as {@code telling} says, whatever that costs. */
    private static Running answering(String source, LeafTelling telling,
            Function<String, String> implementation) {
        return Running.answeredBy(Compiled.module(Compiled.program(List.of(source)), telling),
                (reachOut, arguments) -> implementation.apply(arguments));
    }
}
