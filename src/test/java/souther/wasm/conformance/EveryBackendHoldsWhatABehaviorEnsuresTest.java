package souther.wasm.conformance;

import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;
import souther.wasm.BehaviorCases;

/**
 * What a call answers where a behavior on its way declares what its answer keeps, held to one
 * fixture.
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
 * <p>The wasm module is made to answer each case through every way a call crosses into it
 * ({@link BehaviorCases}). The JVM, which runs a host's answer through a Java class of its own, is
 * not yet (#86).
 */
class EveryBackendHoldsWhatABehaviorEnsuresTest {

    @TestFactory
    Stream<DynamicNode> theWasmModule() {
        return BehaviorCases.in(Path.of("conformance/behaviors"));
    }
}
