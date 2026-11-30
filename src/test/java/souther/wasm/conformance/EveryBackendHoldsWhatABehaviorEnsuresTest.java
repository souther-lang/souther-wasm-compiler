package souther.wasm.conformance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import souther.wasm.Compiled;
import souther.wasm.Running;
import souther.wasm.abi.FailureCause;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What a call answers where a behavior on its way declares what its answer keeps, held to one
 * fixture.
 *
 * <p>Each case in {@code conformance/behaviors} says what is called, what a host answers for each
 * behavior the model leaves to one, and what comes back: the value, or the run ending for the
 * reason Souther names ({@code AbortKind}), never a backend's number for it. So a backend is held
 * to the language's reason and the fixture says nothing of how one writes it down.
 *
 * <p>Every case reaches what it holds through a body or a stage. A host's answer to an injected
 * behavior called straight from outside is a crossing into generated code on this backend and not
 * on the JVM, whose Java caller calls the injected behavior itself, and no case says what both
 * answer there. The wasm module is the one backend run here; the JVM, which runs a host's answer
 * through a Java class of its own, is not yet (#86).
 */
class EveryBackendHoldsWhatABehaviorEnsuresTest {

    private static final Path FIXTURES = Path.of("conformance/behaviors");

    @TestFactory
    Stream<DynamicNode> theWasmModule() {
        List<DynamicNode> files = new ArrayList<>();
        for (Path file : fixtures()) {
            JsonNode fixture = Boundaries.document(read(file));
            String model = fixture.get("model").asString();
            List<DynamicNode> cases = new ArrayList<>();
            for (JsonNode each : fixture.get("cases")) {
                cases.add(DynamicTest.dynamicTest(each.get("about").asString(), () ->
                        assertThat(wasm(model, each)).describedAs(each.get("about").asString())
                                .isEqualTo(each.get("expect"))));
            }
            files.add(DynamicContainer.dynamicContainer(file.getFileName().toString(), cases));
        }
        return files.stream().map(DynamicNode.class::cast);
    }

    /**
     * What the wasm module answers for one case: the value under {@code value}, or the reason the
     * run ended under {@code abort}. A host answers each call out with what the case gives for the
     * behavior the call out is numbered for in {@code souther:surface}.
     */
    private static JsonNode wasm(String model, JsonNode each) {
        byte[] module = Compiled.module(Compiled.program(List.of(model)));
        Map<Integer, String> answering = new HashMap<>();
        JsonNode surface = Boundaries.document(Running.customSection(module, "souther:surface"));
        for (JsonNode declared : surface.get("modules")) {
            for (JsonNode behavior : declared.get("behaviors")) {
                if (behavior.has("reachOut")) {
                    String name = declared.get("name").asString() + "."
                            + behavior.get("name").asString();
                    JsonNode answer = each.get("host").get(name);
                    answering.put(behavior.get("reachOut").asInt(),
                            answer == null ? null : answer.toString());
                }
            }
        }
        Running running = Running.answeredBy(module, (reachOut, arguments) -> {
            String answer = answering.get(reachOut);
            if (answer == null) {
                throw new AssertionError("the case gives no answer for call out " + reachOut);
            }
            return answer;
        });

        String call = each.get("call").asString();
        String arguments = each.get("arguments").toString();
        if (!each.get("expect").has("abort")) {
            return Boundaries.document(running.answerOf(call, arguments));
        }
        String ended = running.endingOf(call, arguments, record -> record.cause()
                .map(cause -> switch (cause) {
                    case FailureCause.Language language -> language.kind().name();
                    case FailureCause.Wasm wasm -> wasm.fault().name();
                })
                .orElse("reason " + record.reason()));
        ObjectNode said = (ObjectNode) Boundaries.document("{}");
        said.put("abort", ended);
        return said;
    }

    private static List<Path> fixtures() {
        try (Stream<Path> listed = Files.list(FIXTURES)) {
            return listed.filter(file -> file.toString().endsWith(".json")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
