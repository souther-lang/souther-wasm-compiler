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
import java.util.function.Function;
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
 * Calls stated as a fixture, each made through every way a backend is called that the fixture is
 * held through.
 *
 * <p>A fixture is a model and its cases, in order: what is called with which arguments, what a
 * host answers for each behavior the model leaves to one, and what comes back — {@code value}, or
 * the run ending for the reason Souther names ({@code abort}, an {@code AbortKind}, or a
 * {@code WasmFault} where the reason is this backend's own). What a case states is said once, and
 * the ways a backend is called are listed once each ({@link #throughTheWasmModule},
 * {@link #throughTheJvm}), so every case is made through every way in it is held through and a way
 * in added is one every case is made through: none is a pair someone remembered to write.
 *
 * <p>Every way in is held to the same thing. A call comes to an {@link Outcome}, which is either
 * the value it answered, read back as the document a case states it as, or the name of the reason
 * it ended for, and nothing in between; a way in says which, and the case is held to it whichever
 * way it came. What a way in observes past that is its own to hold, where it is observed: what a
 * wasm call took of the arena is handed back and asked to be all of it, and the record a host is
 * handed where a call ended is asked to be the module's own record of this call
 * ({@link #wasm}). None of it is compared across backends, which observe the reason each their own
 * way.
 *
 * <p>The cases of a fixture are made in order on one instance for each way into the wasm module,
 * so a case after one that ended is also a call answered after a call ended. The JVM builds the
 * behavior a case calls for that case ({@link JvmCalling}), since a class it wrote holds nothing
 * one call leaves for the next.
 */
public final class BehaviorCases {

    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    private BehaviorCases() {
    }

    /** Every fixture in {@code directory}, a container each, through every way into a module. */
    public static Stream<DynamicNode> throughTheWasmModule(Path directory) {
        List<Way> ways = new ArrayList<>();
        for (Crossing crossing : Crossing.values()) {
            ways.add(new Way(crossing.name(),
                    sources -> wasm(crossing.instance(Compiled.program(sources)))));
        }
        return in(directory, ways);
    }

    /** Every fixture in {@code directory}, a container each, through the classes the JVM writes. */
    public static Stream<DynamicNode> throughTheJvm(Path directory) {
        return in(directory, List.of(new Way("JVM", JvmCalling::of)));
    }

    /** A way a backend is called, and how one is made for a model's sources. */
    private record Way(String name, Function<List<String>, Calling> opening) {
    }

    private static Stream<DynamicNode> in(Path directory, List<Way> ways) {
        List<DynamicNode> files = new ArrayList<>();
        for (Path file : fixtures(directory)) {
            JsonNode fixture = JSON.readTree(read(file));
            List<String> sources = List.of(fixture.get("model").asString());
            List<DynamicNode> crossings = new ArrayList<>();
            for (Way way : ways) {
                // One for the whole of a way in, made when its first case runs.
                Calling[] calling = new Calling[1];
                List<DynamicNode> cases = new ArrayList<>();
                for (JsonNode each : fixture.get("cases")) {
                    cases.add(DynamicTest.dynamicTest(each.get("about").asString(), () -> {
                        if (calling[0] == null) {
                            calling[0] = way.opening().apply(sources);
                        }
                        held(calling[0], each);
                    }));
                }
                crossings.add(DynamicContainer.dynamicContainer(way.name(), cases));
            }
            files.add(DynamicContainer.dynamicContainer(file.getFileName().toString(), crossings));
        }
        return files.stream().map(DynamicNode.class::cast);
    }

    /** One case made through one way in, held to what it states. */
    private static void held(Calling calling, JsonNode each) {
        String called = each.get("call").asString();
        JsonNode expected = each.get("expect");
        switch (calling.call(called, each.get("arguments"), each.get("host"))) {
            case Outcome.Answered answered -> assertThat(answered.document())
                    .describedAs("%s answered", called).isEqualTo(expected);
            case Outcome.Ended ended -> {
                assertThat(expected.has("abort"))
                        .describedAs("%s ended for %s, where %s was expected", called,
                                ended.reason(), expected)
                        .isTrue();
                assertThat(ended.reason()).describedAs("what %s ended for", called)
                        .isEqualTo(expected.get("abort").asString());
            }
        }
    }

    /** What a call came to: the value it answered, or the reason it ended for. */
    sealed interface Outcome {

        /** The document a call answers, {@code {"value": ...}} or the issues. */
        record Answered(JsonNode document) implements Outcome {
        }

        /** The name Souther gives the reason, or the backend's own where it is its own. */
        record Ended(String reason) implements Outcome {
        }
    }

    /** A backend made for one model, called as a case says with the host a case says behind it. */
    interface Calling {

        /** The call made with {@code host} answering for it, and what it came to. */
        Outcome call(String behavior, JsonNode arguments, JsonNode host);
    }

    /**
     * A wasm way in, held past what it answered to what it leaves: the arena a call took handed
     * back whole, and an ended call's record, as a host is handed it, the module's record of this
     * call.
     */
    private static Calling wasm(Instance instance) {
        return (export, arguments, host) -> {
            Running running = instance.running();
            instance.answering(host);
            int snapshot = running.call(RuntimeAbi.FAILURE_GENERATION);
            int mark = running.call(RuntimeAbi.ALLOC_MARK);
            Came came;
            try {
                came = instance.call(export, arguments);
            } finally {
                running.call(RuntimeAbi.ALLOC_RESET, mark);
            }
            assertThat(running.call(RuntimeAbi.ALLOC_MARK)).describedAs("the arena handed back")
                    .isEqualTo(mark);
            return switch (came) {
                case Came.Answered answered -> new Outcome.Answered(answered.document());
                case Came.Ended ended -> {
                    FailureRecord record = running.failureRecord();
                    assertThat(record.describesTrapAfter(snapshot))
                            .describedAs("a record of this call").isTrue();
                    // What a host is handed where the call ended is the record, whichever way it
                    // came.
                    assertThat(ended.record()).isEqualTo(new CanonicalValues.Ended(record.reason(),
                            record.descriptor(), record.aux0(), record.aux1()));
                    yield new Outcome.Ended(nameOf(record));
                }
            };
        };
    }

    private static String nameOf(FailureRecord record) {
        return record.cause()
                .map(cause -> switch (cause) {
                    case FailureCause.Language language -> language.kind().name();
                    case FailureCause.Wasm wasm -> wasm.fault().name();
                })
                .orElse("reason " + record.reason());
    }

    /** What a call into a wasm module came to, as the way in hands it to a host. */
    private sealed interface Came {

        /** The document a JSON export answers, {@code {"value": ...}} or the issues. */
        record Answered(JsonNode document) implements Came {
        }

        /** The record of a call that ended, as the way in hands it to a host. */
        record Ended(CanonicalValues.Ended record) implements Came {
        }
    }

    /** A module written for one way in, with a host behind it answering what a case says. */
    private interface Instance {

        Running running();

        void answering(JsonNode host);

        /** The call made, and what it came to read before its arena is handed back. */
        Came call(String export, JsonNode arguments);
    }

    /**
     * Every way a call crosses into a module: the core module's JSON export, the function a JSON
     * component lifts, and the function a typed component lifts.
     */
    private enum Crossing {

        CORE_JSON {
            @Override
            Instance instance(CheckedProgram program) {
                return new JsonHost(Compiled.module(program)) {
                    @Override
                    public Came call(String export, JsonNode arguments) {
                        Running running = running();
                        String written = arguments.toString();
                        try {
                            long[] answer = running.callWithString(export,
                                    running.staged(written),
                                    written.getBytes(StandardCharsets.UTF_8).length);
                            return new Came.Answered(JSON.readTree(new String(
                                    running.read((int) answer[0], (int) answer[1]),
                                    StandardCharsets.UTF_8)));
                        } catch (ChicoryException ended) {
                            FailureRecord record = running.failureRecord();
                            return new Came.Ended(new CanonicalValues.Ended(record.reason(),
                                    record.descriptor(), record.aux0(), record.aux1()));
                        }
                    }
                };
            }
        },

        COMPONENT_JSON {
            @Override
            Instance instance(CheckedProgram program) {
                CanonicalValues protocol = CanonicalValues.ofTheProtocol();
                // What a JSON component's function answers, laid out where the typed one's is.
                WitType answers = new WitType.ResultOf(WitType.STRING,
                        new WitType.Named(null, TypedOffering.ENDED));
                return new JsonHost(Compiled.insideComponent(program)) {
                    @Override
                    public Came call(String export, JsonNode arguments) {
                        Running running = running();
                        String written = arguments.toString();
                        int area = running.call(Component.Lifted.wrapping(export),
                                running.staged(written),
                                written.getBytes(StandardCharsets.UTF_8).length);
                        int held = area + protocol.abi().payloadOffset(answers);
                        Came outcome = protocol.isOk(running.instance(), answers, area)
                                ? new Came.Answered(JSON.readTree(
                                        protocol.textAt(running.instance(), held)))
                                : new Came.Ended(protocol.endedRecordAt(running.instance(), held));
                        running.run(Component.Lifted.POST_RETURN);
                        return outcome;
                    }
                };
            }
        },

        TYPED {
            @Override
            Instance instance(CheckedProgram program) {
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
                return new Instance() {
                    @Override
                    public Running running() {
                        return running;
                    }

                    @Override
                    public void answering(JsonNode answers) {
                        host[0] = answers;
                    }

                    @Override
                    public Came call(String export, JsonNode arguments) {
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
                        Came outcome = ended != null ? new Came.Ended(ended)
                                : new Came.Answered(JSON.readTree("{\"value\":"
                                        + values.read(running.instance(), function.answers(),
                                                area + abi.payloadOffset(function.refusing()))
                                        + "}"));
                        running.run(Component.Lifted.POST_RETURN);
                        return outcome;
                    }
                };
            }
        };

        abstract Instance instance(CheckedProgram program);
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
    private abstract static class JsonHost implements Instance {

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
