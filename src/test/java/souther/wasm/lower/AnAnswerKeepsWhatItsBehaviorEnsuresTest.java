package souther.wasm.lower;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import souther.compiler.abort.AbortKind;
import souther.wasm.BehaviorCases;
import souther.wasm.Compiled;
import souther.wasm.Running;
import souther.wasm.abi.FailureCause;
import souther.wasm.abi.FailureRecord;
import souther.wasm.abi.WasmFault;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * What this backend writes to hold a behavior's answer to what it ensures, past what every
 * backend is held to ({@code EveryBackendHoldsWhatABehaviorEnsuresTest}).
 *
 * <p>Which answer ends a call and which is answered is the language's, and is stated once in the
 * conformance fixture, made through every way a call crosses into a module. What is here is this
 * backend's own: a call straight to the export of a behavior a host implements, which only a
 * module that exports one has; which leaf an answer is told however this compile tells it, and past
 * the rules one word says of; what a host's answer is held to first; and what the surface says of
 * each behavior's rules.
 *
 * <p>An answer that keeps every rule is held once for each call by construction: the entry
 * {@code reached} holds for the behavior is the one function that holds it, and it calls what comes
 * to the answer once. What is asked here of that is that the host is.
 */
class AnAnswerKeepsWhatItsBehaviorEnsuresTest {

    /** A call straight to a host's behavior, through every way a call crosses in. */
    @TestFactory
    Stream<DynamicNode> holdsAHostsAnswerWhereItsOwnExportIsCalled() {
        return BehaviorCases.in(Path.of("src/test/resources/souther/wasm/lower/ensures"));
    }

    private static final String INJECTED = """
            module ensured

            behavior next : (n: Int) -> Int
                ensures larger = value > n

            behavior asked : (n: Int) -> Int depends on next

            let asked (n, next) = next(n) + 0
            """;

    @Test
    void callsTheHostOnceEachTimeTheBehaviorIsCalled() {
        List<String> asked = new ArrayList<>();
        Running host = answering(INJECTED, arguments -> {
            asked.add(arguments);
            return "9";
        });

        assertThat(host.answerOf("ensured.asked", "[3]")).isEqualTo("{\"value\":9}");
        assertThat(asked).containsExactly("[3]");
    }

    /** An answer outside its type is the host breaking what it owes, and no rule is asked of it. */
    @Test
    void holdsTheTypeOfAHostsAnswerBeforeWhatItEnsures() {
        Running host = answering(INJECTED, arguments -> "\"three\"");

        assertThat(host.endingOf("ensured.next", "[3]", FailureRecord::cause))
                .contains(new FailureCause.Wasm(WasmFault.INVALID_HOST_ANSWER));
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
    void holdsEveryRuleAnAnswerIsTheCaseOfHoweverItsLeafIsTold(LeafTelling telling) {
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

    /**
     * What the surface says of each behavior's rules: where the module holds them, which Souther
     * decides, and each rule's name and case, in the order the declaration has them; and nothing
     * of a behavior that declares none.
     */
    @Test
    void saysWhereEachBehaviorsRulesAreHeldAndOfWhichCase() {
        JsonNode surface = new ObjectMapper().readTree(Running.customSection(
                Compiled.module(Compiled.program(List.of(OVERLAPPING, INJECTED, """
                        module bodied

                        behavior source : (n: Int) -> Int

                        behavior raised : (n: Int) -> Int depends on source
                            ensures larger = value > n

                        let raised (n, source) = source(n)
                        """))), "souther:surface"));

        assertThat(ensuresOf(surface, "overlapping", "find")).isEqualTo(new ObjectMapper().readTree("""
                {"held":"crossing","rules":[
                  {"name":null,"case":{"is":"declared","module":"overlapping","name":"Found"}},
                  {"name":null,"case":{"is":"declared","module":"overlapping","name":"Errors"}},
                  {"name":null,"case":{"is":"declared","module":"overlapping","name":"NotFound"}}]}
                """));
        assertThat(ensuresOf(surface, "ensured", "next")).isEqualTo(new ObjectMapper().readTree("""
                {"held":"crossing","rules":[{"name":"larger","case":null}]}
                """));
        assertThat(ensuresOf(surface, "bodied", "raised")).isEqualTo(new ObjectMapper().readTree("""
                {"held":"callee","rules":[{"name":"larger","case":null}]}
                """));
        assertThat(ensuresOf(surface, "ensured", "asked")).isNull();
        assertThat(ensuresOf(surface, "bodied", "source")).isNull();
    }

    private static JsonNode ensuresOf(JsonNode surface, String module, String behavior) {
        for (JsonNode declared : surface.get("modules")) {
            if (declared.get("name").asString().equals(module)) {
                for (JsonNode each : declared.get("behaviors")) {
                    if (each.get("name").asString().equals(behavior)) {
                        return each.get("ensures");
                    }
                }
            }
        }
        throw new AssertionError(module + "." + behavior + " is not on the surface");
    }

    private static void assertEndedUnheld(Running host, String export, String arguments) {
        assertThat(host.endingOf(export, arguments, FailureRecord::cause))
                .describedAs(export + " " + arguments)
                .contains(new FailureCause.Language(AbortKind.ENSURES_NOT_HELD));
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
