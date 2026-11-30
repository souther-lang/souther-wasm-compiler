package souther.wasm;

import static org.assertj.core.api.Assertions.assertThat;

import com.dylibso.chicory.wasm.ChicoryException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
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
import souther.compiler.program.CheckedData;
import souther.compiler.program.CheckedModule;
import souther.compiler.program.CheckedProgram;
import souther.wasm.abi.FailureCause;
import souther.wasm.abi.FailureRecord;
import souther.wasm.abi.RuntimeAbi;
import souther.wasm.link.CanonicalAbi;
import souther.wasm.link.Component;
import souther.wasm.link.TypedOffering;
import souther.wasm.link.WitType;
import souther.wasm.lower.WasmCompiler;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Calls stated as a fixture, each made through every way a call crosses into a module this backend
 * writes.
 *
 * <p>A fixture is a model and its cases, in order: what is called with which arguments, what a
 * host answers for each behavior the model leaves to one, and what comes back — {@code value}, or
 * the run ending for the reason Souther names ({@code abort}, an {@code AbortKind}, or a
 * {@code WasmFault} where the reason is this backend's own). What a case states is said once, and
 * the ways in are listed here once ({@link Crossing}), so every case is made through every way in
 * and a way in added is one every case is made through: none is a pair someone remembered to
 * write.
 *
 * <p>Every way in is held to the same thing. A call comes to an {@link Outcome}, which is either
 * the value it answered, read back as the document a case states it as, or what it ended with, and
 * nothing in between; a way in says which, and the case is held to it whichever way it came. What
 * a call took of the arena is handed back by this and not by each way in, and is asked to be all of
 * it, so a case after one that ended is a call made as the first one was.
 *
 * <p>The cases of a fixture are made in order on one instance for each way in, so a case after
 * one that ended is also a call answered after a call ended.
 */
public final class BehaviorCases {

    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    private BehaviorCases() {
    }

    /** Every fixture in {@code directory}, a container each, through every way in. */
    public static Stream<DynamicNode> in(Path directory) {
        List<DynamicNode> files = new ArrayList<>();
        for (Path file : fixtures(directory)) {
            JsonNode fixture = JSON.readTree(read(file));
            CheckedProgram program = Compiled.program(List.of(fixture.get("model").asString()));
            List<DynamicNode> crossings = new ArrayList<>();
            for (Crossing crossing : Crossing.values()) {
                // One instance for the whole of a way in, made when its first case runs.
                Calling[] calling = new Calling[1];
                List<DynamicNode> cases = new ArrayList<>();
                for (JsonNode each : fixture.get("cases")) {
                    cases.add(DynamicTest.dynamicTest(each.get("about").asString(), () -> {
                        if (calling[0] == null) {
                            calling[0] = crossing.calling(program);
                        }
                        held(calling[0], each);
                    }));
                }
                crossings.add(DynamicContainer.dynamicContainer(crossing.name(), cases));
            }
            files.add(DynamicContainer.dynamicContainer(file.getFileName().toString(), crossings));
        }
        return files.stream().map(DynamicNode.class::cast);
    }

    /** One case made through one way in, held to what it states. */
    private static void held(Calling calling, JsonNode each) {
        Running running = calling.running();
        calling.answering(each.get("host"));
        String export = each.get("call").asString();
        JsonNode expected = each.get("expect");
        int snapshot = running.call(RuntimeAbi.FAILURE_GENERATION);
        int mark = running.call(RuntimeAbi.ALLOC_MARK);
        Outcome outcome;
        try {
            outcome = calling.call(export, each.get("arguments"));
        } finally {
            running.call(RuntimeAbi.ALLOC_RESET, mark);
        }
        assertThat(running.call(RuntimeAbi.ALLOC_MARK)).describedAs("the arena handed back")
                .isEqualTo(mark);
        switch (outcome) {
            case Outcome.Answered answered -> assertThat(answered.document())
                    .describedAs("%s answered", export).isEqualTo(expected);
            case Outcome.Ended ended -> {
                assertThat(expected.has("abort"))
                        .describedAs("%s ended with %s, where %s was expected", export, ended,
                                expected)
                        .isTrue();
                FailureRecord record = running.failureRecord();
                assertThat(record.describesTrapAfter(snapshot)).describedAs("a record of this call")
                        .isTrue();
                assertThat(nameOf(record)).isEqualTo(expected.get("abort").asString());
                // What a host is handed where the call ended is the record, whichever way it came.
                assertThat(ended.record()).isEqualTo(new CanonicalValues.Ended(record.reason(),
                        record.descriptor(), record.aux0(), record.aux1()));
            }
        }
    }

    private static String nameOf(FailureRecord record) {
        return record.cause()
                .map(cause -> switch (cause) {
                    case FailureCause.Language language -> language.kind().name();
                    case FailureCause.Wasm wasm -> wasm.fault().name();
                })
                .orElse("reason " + record.reason());
    }

    /** What a call came to: the value it answered, or what it ended with. */
    private sealed interface Outcome {

        /** The document a JSON export answers, {@code {"value": ...}} or the issues. */
        record Answered(JsonNode document) implements Outcome {
        }

        /** The record of a call that ended, as the way in hands it to a host. */
        record Ended(CanonicalValues.Ended record) implements Outcome {
        }
    }

    /** A module written for one way in, with a host behind it answering what a case says. */
    private interface Calling {

        Running running();

        void answering(JsonNode host);

        /** The call made, and what it came to read before its arena is handed back. */
        Outcome call(String export, JsonNode arguments);
    }

    /**
     * Every way a call crosses into a module: the core module's JSON export, the function a JSON
     * component lifts, and the function a typed component lifts.
     */
    private enum Crossing {

        CORE_JSON {
            @Override
            Calling calling(CheckedProgram program) {
                return new JsonHost(Compiled.module(program)) {
                    @Override
                    public Outcome call(String export, JsonNode arguments) {
                        Running running = running();
                        String written = arguments.toString();
                        try {
                            long[] answer = running.callWithString(export,
                                    running.staged(written),
                                    written.getBytes(StandardCharsets.UTF_8).length);
                            return new Outcome.Answered(JSON.readTree(new String(
                                    running.read((int) answer[0], (int) answer[1]),
                                    StandardCharsets.UTF_8)));
                        } catch (ChicoryException ended) {
                            FailureRecord record = running.failureRecord();
                            return new Outcome.Ended(new CanonicalValues.Ended(record.reason(),
                                    record.descriptor(), record.aux0(), record.aux1()));
                        }
                    }
                };
            }
        },

        COMPONENT_JSON {
            @Override
            Calling calling(CheckedProgram program) {
                CanonicalValues protocol = CanonicalValues.ofTheProtocol();
                // What a JSON component's function answers, laid out where the typed one's is.
                WitType answers = new WitType.ResultOf(WitType.STRING,
                        new WitType.Named(null, TypedOffering.ENDED));
                return new JsonHost(Compiled.insideComponent(program)) {
                    @Override
                    public Outcome call(String export, JsonNode arguments) {
                        Running running = running();
                        String written = arguments.toString();
                        int area = running.call(Component.Lifted.wrapping(export),
                                running.staged(written),
                                written.getBytes(StandardCharsets.UTF_8).length);
                        int held = area + protocol.abi().payloadOffset(answers);
                        Outcome outcome = running.instance().memory().read(area) == 0
                                ? new Outcome.Answered(JSON.readTree(
                                        protocol.textAt(running.instance(), held)))
                                : new Outcome.Ended(protocol.endedRecordAt(running.instance(), held));
                        running.run(Component.Lifted.POST_RETURN);
                        return outcome;
                    }
                };
            }
        },

        TYPED {
            @Override
            Calling calling(CheckedProgram program) {
                WasmCompiler.TypedCompiled compiled = Compiled.typed(program);
                taggedAsRead(compiled.core());
                TypedOffering offering = compiled.build().offering();
                CanonicalValues values = new CanonicalValues(offering, namesIn(program));
                CanonicalAbi abi = values.abi();
                Map<Integer, String> reached = reachedIn(compiled.core());
                JsonNode[] host = new JsonNode[1];
                Running running = Running.linkedAnswering(compiled.core(), (instance, at) -> {
                    String behavior = reached.get((int) at[0]);
                    TypedOffering.Function function = functionOf(offering.reached(), behavior);
                    CanonicalAbi.CoreSignature lowered = abi.lowered(parametersOf(function),
                            function.answers());
                    values.answer(instance, answerOf(host[0], behavior), function.answers(),
                            lowered.answerInMemory(), (int) at[2]);
                    return new long[] {0};
                });
                return new Calling() {
                    @Override
                    public Running running() {
                        return running;
                    }

                    @Override
                    public void answering(JsonNode answers) {
                        host[0] = answers;
                    }

                    @Override
                    public Outcome call(String export, JsonNode arguments) {
                        TypedOffering.Function function = functionOf(offering.behaviors(), export);
                        List<WitType> parameters = parametersOf(function);
                        if (abi.lifted(parameters, function.refusing()).argumentsInMemory()) {
                            throw new IllegalArgumentException(export + " takes its arguments in"
                                    + " memory, which no case here hands over");
                        }
                        List<Long> flat = new ArrayList<>();
                        for (int i = 0; i < parameters.size(); i++) {
                            flat.addAll(values.flattened(running.instance(), arguments.get(i),
                                    parameters.get(i)));
                        }
                        int area = (int) running.callWith(Component.Lifted.typed(export),
                                flat.stream().mapToLong(Long::longValue).toArray())[0];
                        CanonicalValues.Ended ended = values.endedAt(running.instance(),
                                function.refusing(), area);
                        // Its ok read back as the document a JSON export answers it as, so the
                        // case is held to one thing whichever way it came in.
                        Outcome outcome = ended != null ? new Outcome.Ended(ended)
                                : new Outcome.Answered(JSON.readTree("{\"value\":"
                                        + values.read(running.instance(), function.answers(),
                                                area + abi.payloadOffset(function.refusing()))
                                        + "}"));
                        running.run(Component.Lifted.POST_RETURN);
                        return outcome;
                    }
                };
            }
        };

        abstract Calling calling(CheckedProgram program);
    }

    /**
     * What each name WIT writes stands for in the model: every declaration's and every field's,
     * which is what a value read back is written with.
     */
    private static Map<String, String> namesIn(CheckedProgram program) {
        Map<String, String> names = new HashMap<>();
        for (CheckedModule module : program.modules()) {
            for (CheckedData data : module.data()) {
                names.put(Component.interfaceName(data.name().name()), data.name().name());
                if (data instanceof CheckedData.Product product) {
                    product.fields().forEach(field ->
                            names.put(Component.interfaceName(field.name()), field.name()));
                }
            }
        }
        return names;
    }

    /**
     * Refuses a module whose surface tags a case of a sum under a key {@link CanonicalValues} does
     * not lay out or read, rather than lay a case out under the wrong one.
     */
    private static void taggedAsRead(byte[] module) {
        JSON.readTree(Running.customSection(module, "souther:surface")).findValues("form")
                .forEach(form -> {
                    if (form.path("is").asString("").equals("discriminated")
                            && !form.path("tag").asString("").equals(CanonicalValues.TAG)) {
                        throw new IllegalArgumentException("a case tagged under "
                                + form.path("tag") + ", which the typed way in does not read");
                    }
                });
    }

    /** A way in whose host answers the document a case states for the behavior reached. */
    private abstract static class JsonHost implements Calling {

        private final Running running;
        private JsonNode host;

        JsonHost(byte[] module) {
            Map<Integer, String> reached = reachedIn(module);
            this.running = Running.answeredBy(module,
                    (reachOut, arguments) -> answerOf(host, reached.get(reachOut)).toString());
        }

        @Override
        public Running running() {
            return running;
        }

        @Override
        public void answering(JsonNode answers) {
            host = answers;
        }
    }

    /** Each behavior a module reaches out for, by the number its call out carries. */
    private static Map<Integer, String> reachedIn(byte[] module) {
        Map<Integer, String> reached = new HashMap<>();
        JsonNode surface = JSON.readTree(Running.customSection(module, "souther:surface"));
        for (JsonNode declared : surface.get("modules")) {
            for (JsonNode behavior : declared.get("behaviors")) {
                if (behavior.has("reachOut")) {
                    reached.put(behavior.get("reachOut").asInt(),
                            declared.get("name").asString() + "." + behavior.get("name").asString());
                }
            }
        }
        return reached;
    }

    private static JsonNode answerOf(JsonNode host, String behavior) {
        JsonNode answer = host == null ? null : host.get(behavior);
        if (answer == null) {
            throw new AssertionError("the case gives no answer for " + behavior);
        }
        return answer;
    }

    private static TypedOffering.Function functionOf(
            Map<String, Map<String, TypedOffering.Function>> functions, String behavior) {
        int dot = behavior.lastIndexOf('.');
        return functions.get(behavior.substring(0, dot)).get(behavior.substring(dot + 1));
    }

    private static List<WitType> parametersOf(TypedOffering.Function function) {
        return function.parameters().stream().map(WitType.Field::type).toList();
    }

    private static List<Path> fixtures(Path directory) {
        try (Stream<Path> listed = Files.list(directory)) {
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
