package souther.wasm.lower;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import souther.compiler.Compiler;
import souther.compiler.abort.AbortKind;
import souther.compiler.jvm.ClassFileImage;
import souther.compiler.meta.ModulePath;
import souther.compiler.program.CheckedProgram;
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
 * backend is held to ({@code EveryBackendAnswersACallAsTheFixtureSaysTest}).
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
        return BehaviorCases.throughTheWasmModule(
                Path.of("src/test/resources/souther/wasm/lower/ensures"));
    }

    private static final String INJECTED = """
            module ensured

            behavior next : (n: Int) -> Int
                ensures larger = value > n

            behavior asked : (n: Int) -> Int depends on next

            let asked (n, next) = next(n) + 0

            behavior raised : (n: Int) -> Int depends on next
                ensures kept = value > n

            let raised (n, next) = next(n)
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

    /**
     * A sum of two sums' leaves, a rule for each case the answer may be, and more rules than one
     * word says which apply. Rules are numbered as declared: the rule of Found is 0, {@code rK} is
     * K + 1, the rule of Errors 33 and that of NotFound 34, and a word says of 31, so {@code r29}
     * is the last of the first word and {@code r30} the first of the second. Each {@code rK} is
     * broken by one argument and no other, so whether the rule at each bit is held is asked of
     * that rule alone.
     */
    private static final String OVERLAPPING = """
            module overlapping

            data Found    = { id: Int }
            data NotFound = { id: Int }
            data Gone     = { id: Int }
            data Errors   = NotFound | Gone

            behavior find : (id: Int) -> Found | Errors
                ensures Found -> value.id == id
            %s    ensures Errors -> id >= 0
                ensures NotFound -> value.id == id
            """.formatted(IntStream.range(0, 32)
                    .mapToObj(i -> "    ensures r" + i + " = Errors -> id /= " + i + "\n")
                    .collect(Collectors.joining()));

    /**
     * Every rule an answer is the case of and none it is not, told by comparing with each leaf and
     * by one lookup of it, the two ways which rules apply is told; the other ways of telling a leaf
     * come to one of these here. On one instance, each answer the host gives after the last.
     */
    @ParameterizedTest
    @EnumSource(value = LeafTelling.class, names = {"COMPARING", "LOOKING_UP"})
    void holdsEveryRuleAnAnswerIsTheCaseOfAndNoOther(LeafTelling telling) {
        String[] answer = new String[1];
        Running host = answering(OVERLAPPING, telling, arguments -> answer[0]);
        Function<String, Running> answering = given -> {
            answer[0] = given;
            return host;
        };

        // 100 is no rK's, so what each case is held to is its own case's rule and that of Errors.
        assertThat(answering.apply("{\"type\":\"NotFound\",\"id\":100}")
                .answerOf("overlapping.find", "[100]"))
                .isEqualTo("{\"value\":{\"type\":\"NotFound\",\"id\":100}}");
        // Keeps the rule of Errors and breaks the one of NotFound, which it is a case of as well.
        assertEndedUnheld(answering.apply("{\"type\":\"NotFound\",\"id\":105}"),
                "overlapping.find", "[100]");
        // And the rule of Errors is held of a NotFound too, not only the one naming it.
        assertEndedUnheld(answering.apply("{\"type\":\"NotFound\",\"id\":-1}"),
                "overlapping.find", "[-1]");
        // A Gone is no NotFound, so the rule of NotFound is not held of it.
        assertThat(answering.apply("{\"type\":\"Gone\",\"id\":105}")
                .answerOf("overlapping.find", "[100]"))
                .isEqualTo("{\"value\":{\"type\":\"Gone\",\"id\":105}}");
        // The rule at each side of where one word ends and the next begins, each alone.
        for (int k : new int[] {0, 29, 30, 31}) {
            assertEndedUnheld(answering.apply("{\"type\":\"Gone\",\"id\":" + k + "}"),
                    "overlapping.find", "[" + k + "]");
        }
        // The first word's first rule, of Found.
        assertEndedUnheld(answering.apply("{\"type\":\"Found\",\"id\":104}"),
                "overlapping.find", "[100]");
        // A Found is of no rule in the second word, whose lookup finds no leaf for it: the rule of
        // Errors, which -1 breaks, is not held of it.
        assertThat(answering.apply("{\"type\":\"Found\",\"id\":-1}")
                .answerOf("overlapping.find", "[-1]"))
                .isEqualTo("{\"value\":{\"type\":\"Found\",\"id\":-1}}");
    }

    /**
     * A behavior another build implements is held where that build answers, and nothing between
     * the two builds says it is: a call into one is refused rather than written to answer unheld.
     * What refuses it is the reach, since the program's modules are the ones this compile checked
     * and a function for one on the path is none of them.
     */
    @Test
    void refusesACallIntoABehaviorAnotherBuildImplements() {
        Map<String, ClassFileImage> published = Compiler.compile("""
                module lib.held exposing ( raised )

                behavior raised : (n: Int) -> Int
                    ensures larger = value > n

                let raised (n) = n + 1
                """);
        CheckedProgram calling = CheckedProgram.of(List.of("""
                module caller

                import lib.held ( raised )

                behavior asked : (n: Int) -> Int

                let asked (n) = raised(n)
                """), ModulePath.of(published));

        assertThatThrownBy(() -> WasmCompiler.compile(calling))
                .isInstanceOf(NotLowered.class)
                .hasMessageContaining("lib.held.raised");
    }

    /**
     * What the surface says of each behavior's rules: where the module holds them, which Souther
     * decides, and each rule's name and case, in the order the declaration has them; and nothing
     * of a behavior that declares none.
     */
    @Test
    void saysWhereEachBehaviorsRulesAreHeldAndOfWhichCase() {
        JsonNode overlapping = surfaceOf(OVERLAPPING, LeafTelling.COMPARING);
        JsonNode surface = surfaceOf(INJECTED, LeafTelling.BY_COST);

        JsonNode rules = ensuresOf(overlapping, "overlapping", "find").get("rules");
        assertThat(ensuresOf(overlapping, "overlapping", "find").get("held").asString())
                .isEqualTo("crossing");
        assertThat(rules.get(0)).isEqualTo(new ObjectMapper().readTree("""
                {"name":null,"case":{"is":"declared","module":"overlapping","name":"Found"}}"""));
        assertThat(rules.get(1)).isEqualTo(new ObjectMapper().readTree("""
                {"name":"r0","case":{"is":"declared","module":"overlapping","name":"Errors"}}"""));
        assertThat(rules.get(rules.size() - 1)).isEqualTo(new ObjectMapper().readTree("""
                {"name":null,"case":{"is":"declared","module":"overlapping","name":"NotFound"}}"""));
        assertThat(ensuresOf(surface, "ensured", "next")).isEqualTo(new ObjectMapper().readTree("""
                {"held":"crossing","rules":[{"name":"larger","case":null}]}
                """));
        assertThat(ensuresOf(surface, "ensured", "raised")).isEqualTo(new ObjectMapper().readTree("""
                {"held":"callee","rules":[{"name":"kept","case":null}]}
                """));
        assertThat(ensuresOf(surface, "ensured", "asked")).isNull();
    }

    /**
     * What a module {@link #answering} runs for {@code source} says of itself, read off the one
     * told as {@code telling} says. What the surface says of a behavior's rules is the program's and
     * not how a leaf is told, so it is read off a module another test here already asks for, rather
     * than off one compiled only to be read.
     */
    private static JsonNode surfaceOf(String source, LeafTelling telling) {
        return new ObjectMapper().readTree(Running.customSection(Compiled.module(
                Compiled.program(List.of(source)), telling), "souther:surface"));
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
