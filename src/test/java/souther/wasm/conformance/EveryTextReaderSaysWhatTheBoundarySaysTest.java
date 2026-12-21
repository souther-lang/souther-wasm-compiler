package souther.wasm.conformance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;

/**
 * What a document handed over as text comes to, held for every backend that reads the text itself.
 *
 * <p>Which text is one JSON document is a question before any type is asked, and is answered by the
 * backend that takes the text: the wasm module reads it with {@code souther-json-syntax}. The JVM
 * takes a document its host has already read, and the TypeScript glue a value of Raoh's input model,
 * so neither is asked here; what they read is the value a document comes to, which
 * {@code conformance/issues} holds every backend to.
 *
 * <p>So each case in {@code conformance/text} hands its {@code inputText} over as it is, a member
 * written twice, a lone surrogate and a document that is not one included, none of which a fixture
 * of values could say.
 */
class EveryTextReaderSaysWhatTheBoundarySaysTest {

    private static final Path FIXTURES = Path.of("conformance/text");

    @TestFactory
    Stream<DynamicNode> theWasmModule() {
        Boundaries.Wasm reader = new Boundaries.Wasm();
        List<DynamicNode> files = new ArrayList<>();
        for (Path file : fixtures()) {
            JsonNode fixture = Boundaries.document(read(file));
            String model = fixture.get("model").asString();
            List<DynamicNode> cases = new ArrayList<>();
            for (JsonNode each : fixture.get("cases")) {
                String input = each.get("inputText").asString();
                cases.add(DynamicTest.dynamicTest(each.get("about").asString(), () -> {
                    JsonNode answered = reader.read(model, each.get("type").asString(), input);
                    // A case written without what it expects says what was answered, so the fixture
                    // is finished by deciding whether that is right rather than by working it out.
                    assertThat(each.has("expect")).describedAs("a case says what it expects; the module answered "
                            + answered).isTrue();
                    JsonNode expect = each.get("expect");
                    JsonNode expected = expect.isObject() ? expect
                            : Boundaries.document("{\"issues\":" + expect + "}");
                    assertThat(Boundaries.same(answered, expected)).describedAs("the module reading %s answered %s, "
                            + "where the case expects %s", input, answered, expected).isTrue();
                }));
            }
            files.add(DynamicContainer.dynamicContainer(file.getFileName().toString(), cases));
        }
        return files.stream();
    }

    private static List<Path> fixtures() {
        try (Stream<Path> files = Files.list(FIXTURES)) {
            return files.filter(each -> each.toString().endsWith(".json")).sorted().toList();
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
