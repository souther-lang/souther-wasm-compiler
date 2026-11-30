package souther.wasm;

import static org.assertj.core.api.Assertions.assertThat;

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
        calling.answering(each.get("host"));
        String export = each.get("call").asString();
        JsonNode expected = each.get("expect");
        int snapshot = calling.running().call(RuntimeAbi.FAILURE_GENERATION);
        Outcome outcome = calling.call(export, each.get("arguments"));
        if (!expected.has("abort")) {
            assertThat(outcome.ended()).describedAs("%s ended rather than answered", export)
                    .isNull();
            if (outcome.answer() != null) {
                assertThat(outcome.answer()).isEqualTo(expected);
            }
            return;
        }
        assertThat(outcome.ended()).describedAs("%s answered %s", export, outcome.answer())
                .isNotNull();
        FailureRecord record = calling.running().failureRecord();
        assertThat(record.describesTrapAfter(snapshot)).describedAs("a record of this call")
                .isTrue();
        assertThat(nameOf(record)).isEqualTo(expected.get("abort").asString());
        // What a host is handed where the call ended is the record, whichever way it came in.
        assertThat(outcome.ended()).isEqualTo(new CanonicalValues.Ended(record.reason(),
                record.descriptor(), record.aux0(), record.aux1()));
    }

    private static String nameOf(FailureRecord record) {
        return record.cause()
                .map(cause -> switch (cause) {
                    case FailureCause.Language language -> language.kind().name();
                    case FailureCause.Wasm wasm -> wasm.fault().name();
                })
                .orElse("reason " + record.reason());
    }

    /**
     * What a call came to: the document it answered, where the way in answers one, and what it
     * ended with, where it ended.
     */
    private record Outcome(JsonNode answer, CanonicalValues.Ended ended) {
    }

    /** A module written for one way in, with a host behind it answering what a case says. */
    private interface Calling {

        Running running();

        void answering(JsonNode host);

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
                        try {
                            return new Outcome(JSON.readTree(
                                    running().answerOf(export, arguments.toString())), null);
                        } catch (com.dylibso.chicory.wasm.ChicoryException ended) {
                            FailureRecord record = running().failureRecord();
                            return new Outcome(null, new CanonicalValues.Ended(record.reason(),
                                    record.descriptor(), record.aux0(), record.aux1()));
                        }
                    }
                };
            }
        },

        COMPONENT_JSON {
            @Override
            Calling calling(CheckedProgram program) {
                return new JsonHost(Compiled.insideComponent(program)) {
                    @Override
                    public Outcome call(String export, JsonNode arguments) {
                        Running running = running();
                        byte[] utf8 = arguments.toString().getBytes(StandardCharsets.UTF_8);
                        int area = running.call(Component.Lifted.wrapping(export),
                                running.staged(arguments.toString()), utf8.length);
                        // result<string, ended>: the case byte, and at eight what it holds.
                        var memory = running.instance().memory();
                        Outcome outcome = memory.read(area) == 0
                                ? new Outcome(JSON.readTree(memory.readString(
                                        memory.readInt(area + 8), memory.readInt(area + 12))), null)
                                : new Outcome(null, new CanonicalValues.Ended(
                                        memory.readInt(area + 8), memory.readInt(area + 12),
                                        memory.readLong(area + 16), memory.readLong(area + 24)));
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
                TypedOffering offering = compiled.build().offering();
                CanonicalValues values = new CanonicalValues(offering);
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
                        running.run(Component.Lifted.POST_RETURN);
                        // What it answered is read as the type it is, which the JSON ways in
                        // compare; whether it answered at all is what this way in is asked.
                        return new Outcome(null, ended);
                    }
                };
            }
        };

        abstract Calling calling(CheckedProgram program);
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
