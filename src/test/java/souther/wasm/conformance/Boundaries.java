package souther.wasm.conformance;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.unit8.raoh.Err;
import net.unit8.raoh.Issue;
import net.unit8.raoh.Ok;
import net.unit8.raoh.Path;
import net.unit8.raoh.ResourceBundleMessageResolver;
import net.unit8.raoh.Result;
import net.unit8.raoh.decode.Decoder;
import net.unit8.raoh.encode.Encoder;
import souther.wasm.Compiled;
import souther.wasm.Running;
import souther.wasm.abi.RuntimeAbi;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * One model's boundary, read by each backend that reads one, each answer written the same way.
 *
 * <p>What a backend answers for a value of a type is either the value, as it writes it back, or the
 * issues it found, each as its path, its code, its message key and its metadata. Written alike so
 * that two backends are compared by comparing two documents, and a fixture says what both are held
 * to in the same words.
 */
final class Boundaries {

    /**
     * Fractions kept as written, as the spec asks of a reader handing JSON to a decoder, and a
     * member written twice refused: a fixture holding one would say two things of a case and be read
     * as the last.
     */
    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

    private Boundaries() {
    }

    /** A fixture's text, read with its fractions kept. */
    static JsonNode document(String text) {
        return JSON.readTree(text);
    }

    /**
     * Each case's {@code input} in a fixture, in order, as the text the fixture writes it as.
     *
     * <p>What a backend is handed is that text, and not the text a JSON library writes again of
     * what it read: {@code 1.0} handed to a reader of an {@code Int} is a case of its own, and
     * writing it again as {@code 1} or {@code 1.00} would ask a different one.
     */
    static List<String> inputs(String fixture) {
        List<String> inputs = new ArrayList<>();
        try (JsonParser parser = JSON.createParser(fixture)) {
            // The member called input of an object in the array called cases, the fixture's own.
            int depth = 0;
            boolean inCases = false;
            for (JsonToken token = parser.nextToken(); token != null; token = parser.nextToken()) {
                if (token == JsonToken.PROPERTY_NAME && depth == 1) {
                    inCases = parser.currentName().equals("cases");
                } else if (token == JsonToken.PROPERTY_NAME && depth == 3 && inCases
                        && parser.currentName().equals("input")) {
                    parser.nextToken();
                    int from = (int) parser.currentTokenLocation().getCharOffset();
                    parser.skipChildren();
                    parser.finishToken();
                    inputs.add(fixture.substring(from, (int) parser.currentLocation().getCharOffset()));
                } else if (token.isStructStart()) {
                    depth++;
                } else if (token.isStructEnd()) {
                    depth--;
                }
            }
        }
        return inputs;
    }

    /**
     * What a backend answered, made comparable to what a fixture says: every number its amount, so
     * {@code 1.50} and {@code 1.5} are one, as a value of the language is. The order of an object's
     * members is already none of its equality.
     */
    static JsonNode compared(JsonNode node) {
        if (node.isNumber()) {
            return JSON.getNodeFactory().numberNode(node.decimalValue().stripTrailingZeros());
        }
        if (node.isObject()) {
            ObjectNode out = JSON.createObjectNode();
            node.properties().forEach(member -> out.set(member.getKey(), compared(member.getValue())));
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = JSON.createArrayNode();
            node.forEach(element -> out.add(compared(element)));
            return out;
        }
        return node;
    }

    /** Raoh's own catalog, as the JVM resolves an issue's message from it. */
    private static final ResourceBundleMessageResolver CATALOG =
            new ResourceBundleMessageResolver("net.unit8.raoh.messages");

    /**
     * The JVM's reading: the text read as JSON, as a JVM program reads what it is handed, and the
     * generated class's {@code jsonDecoder()} over it. A value it decodes is written back with the
     * class's own {@code encoder()}, which is how the JVM says what it read.
     */
    static JsonNode jvm(String model, String type, String input) {
        ClassLoader loader = Compiled.jvm(List.of(model));
        Result<?> result;
        Encoder<Object, ?> encoder;
        try {
            Class<?> read = loader.loadClass(type);
            Decoder<JsonNode, ?> decoder = (Decoder<JsonNode, ?>) read.getMethod("jsonDecoder").invoke(null);
            encoder = (Encoder<Object, ?>) read.getMethod("encoder").invoke(null);
            result = decoder.decode(document(input), Path.ROOT);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(type + " has no JSON codec the JVM wrote", e);
        }
        ObjectNode answer = JSON.createObjectNode();
        switch (result) {
            case Ok<?> ok -> answer.set("value", JSON.valueToTree(encoder.encode(ok.value())));
            case Err<?> err -> {
                // What a person reads, as the JVM's resolver writes it from Raoh's catalog, in each
                // language the catalog has: what the TypeScript side is held to as well.
                ObjectNode messages = answer.putObject("messages");
                for (Locale locale : List.of(Locale.ENGLISH, Locale.JAPANESE)) {
                    ArrayNode said = messages.putArray(locale.getLanguage());
                    for (Issue resolved : err.issues().resolve(CATALOG, locale).asList()) {
                        said.add(resolved.message());
                    }
                }
                ArrayNode issues = answer.putArray("issues");
                for (Issue issue : err.issues().asList()) {
                    ObjectNode written = issues.addObject();
                    written.put("path", issue.path().toJsonPointer());
                    written.put("code", issue.code());
                    written.put("messageKey", issue.messageKey());
                    written.set("meta", JSON.valueToTree(issue.meta()));
                    if (issue.customMessage()) {
                        written.put("message", issue.message());
                    }
                }
            }
        }
        return answer;
    }

    /**
     * A model's module, linked once, and the number its surface gives each type it reads on its
     * own: every case of a model reads through the same instance, since a decode keeps nothing one
     * case leaves for the next, where linking and reading the surface for each case cost most of
     * what the case did.
     */
    private record Reading(Running running, Map<String, Integer> decodes) {

        static Reading of(String model) {
            byte[] module = Compiled.module(Compiled.program(List.of(model)));
            JsonNode surface = JSON.readTree(Running.customSection(module, "souther:surface"));
            Map<String, Integer> decodes = new HashMap<>();
            for (JsonNode declaration : surface.get("declarations")) {
                if (declaration.has("decode")) {
                    decodes.put(declaration.get("module").asString() + "." + declaration.get("name").asString(),
                            declaration.get("decode").asInt());
                }
            }
            return new Reading(Running.linked(module), decodes);
        }
    }

    /**
     * The wasm module's reading: {@code __souther_decode}, under the number the surface gives.
     *
     * <p>Each model's instance is this reader's, made for the run of cases that asks for it and
     * gone with it, and not one every test in the JVM shares: an instance is called by one caller
     * at a time, and nothing outside the run that made it calls it.
     */
    static final class Wasm {

        private final Map<String, Reading> readings = new HashMap<>();

        JsonNode read(String model, String type, String input) {
            return wasm(readings.computeIfAbsent(model, Reading::of), type, input);
        }
    }

    /** The module's reading of the text as it is: its value as it writes it, or its issues. */
    private static JsonNode wasm(Reading reading, String type, String input) {
        Running running = reading.running();
        Integer number = reading.decodes().get(type);
        if (number == null) {
            throw new IllegalStateException(type + " is no type the module reads on its own");
        }
        // The instance is every case's, so what a reading took of the arena is handed back.
        int mark = running.call(RuntimeAbi.ALLOC_MARK);
        int at = running.staged(input);
        long[] answer = running.callWith("__souther_decode", number, at,
                input.getBytes(StandardCharsets.UTF_8).length);
        JsonNode read = JSON.readTree(new String(
                running.read((int) answer[0], (int) answer[1]), StandardCharsets.UTF_8));
        running.call(RuntimeAbi.ALLOC_RESET, mark);
        return read;
    }
}
