package souther.wasm.conformance;

import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;
import souther.wasm.BehaviorCases;

/**
 * What a call answers, held to one fixture for every backend: where a behavior on its way declares
 * what its answer keeps ({@code ensures.json}), where a body writes an optional, a spread or a
 * function as an expression ({@code forms.json}), and where one model ends a call for each of the
 * reasons a call may end for, a rule's own working out among them ({@code ends.json}).
 *
 * <p>Each case in {@code conformance/behaviors} says what is called, what a host answers for each
 * behavior the model leaves to one, and what comes back: the value, or the run ending for the
 * reason Souther names ({@code AbortKind}), never a backend's number for it. So a backend is held
 * to the language's reason and the fixture says nothing of how one writes it down.
 *
 * <p>Every case is a call a caller makes into Souther on any backend: a behavior with a body, or
 * one written as stages. A call straight to a behavior a host implements is not among them: on the
 * JVM it is a Java caller calling the Java implementation, which crosses into nothing, so no case
 * here could say what both backends answer. This backend's export of one is held by
 * {@code AnAnswerKeepsWhatItsBehaviorEnsuresTest}.
 *
 * <p>Each backend is made to answer every case, and neither is the other's oracle: the wasm module
 * through every way a call crosses into it, and the JVM through the classes it writes, built as a
 * Java caller builds them with a Java class of the host's standing in for each behavior the model
 * leaves to one ({@link BehaviorCases}). A case where the two differ fails for one of them until
 * the fixture says which is right.
 */
class EveryBackendAnswersACallAsTheFixtureSaysTest {

    private static final Path FIXTURES = Path.of("conformance/behaviors");

    @TestFactory
    Stream<DynamicNode> theJvm() {
        return BehaviorCases.throughTheJvm(FIXTURES);
    }

    @TestFactory
    Stream<DynamicNode> theWasmModule() {
        return BehaviorCases.throughTheWasmModule(FIXTURES);
    }
}
