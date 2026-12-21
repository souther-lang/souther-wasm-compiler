package souther.wasm.link;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BinaryOperator;
import java.util.function.Consumer;
import souther.compiler.abort.AbortKind;
import souther.wasm.abi.WasmAbortMapping;
import souther.wasm.abi.WasmFault;

/**
 * What a component offers, written out as a reader of interfaces reads it.
 *
 * <p>The component carries this already — it is in its type section, and a tool that reads
 * components prints it back. What this is for is the reader who has not got the component yet: a
 * caller generating bindings against a program still being written, or a review of what a build
 * would offer before it offers it.
 *
 * <p>So it is written from the same thing the component is built from and never from the component,
 * because two accounts of one offering is one more than there should be.
 */
public final class WitText {

    private WitText() {
    }

    /**
     * The interfaces a program offers and the ones it has to be given, as a reader reads them.
     *
     * @param offering the same thing {@link Component#around(byte[], Offering)} is given
     */
    public static String of(Offering offering) {
        Map<String, Map<String, String>> asked = new LinkedHashMap<>();
        for (Component.Reach reach : offering.reaches()) {
            asked.computeIfAbsent(reach.module(), held -> new LinkedHashMap<>())
                    .put(reach.behavior(), reach.behavior());
        }

        StringBuilder out = new StringBuilder("package root:component;\n\nworld program {\n");
        each(asked, Component::askedUnder, path -> out.append("  import ").append(path).append(";\n"));
        each(offering.behaviors(), Component::offeredAs,
                path -> out.append("  export ").append(path).append(";\n"));
        each(offering.readable(), Component::readAs,
                path -> out.append("  export ").append(path).append(";\n"));
        out.append("}\n");
        packages(out, asked, Component::askedUnder, Component.CALL, TAKES, false);
        packages(out, offering.behaviors(), Component::offeredAs, Component.CALL, TAKES, true);
        packages(out, offering.readable(), Component::readAs, Component.READ, GIVEN, true);
        return out.toString();
    }

    /** Hands on the path of each function's interface, its name escaped, in the order given. */
    private static void each(Map<String, Map<String, String>> modules,
            BinaryOperator<String> interfaceOf, Consumer<String> written) {
        modules.forEach((module, declared) -> declared.keySet().forEach(
                each -> written.accept(path(interfaceOf.apply(module, each)))));
    }

    /**
     * The packages of one kind of function, one per Souther module with any, each holding an
     * interface per function: the function under the one name its kind calls it, and what it
     * answers when it ends.
     *
     * @param ends whether a call of one of these functions can end, which the component's own
     *     functions answer as their {@code err}; what a program reaches out for answers a string
     */
    private static void packages(StringBuilder out, Map<String, Map<String, String>> modules,
            BinaryOperator<String> interfaceOf, String called, String takes, boolean ends) {
        String answers = ends ? "result<string, " + Component.ENDED + ">" : "string";
        for (Map.Entry<String, Map<String, String>> module : modules.entrySet()) {
            String held = null;
            for (String declared : module.getValue().keySet()) {
                String path = path(interfaceOf.apply(module.getKey(), declared));
                if (held == null) {
                    held = path.substring(0, path.indexOf('/'));
                    out.append("\npackage ").append(held).append(path, path.indexOf('@'),
                            path.length()).append(" {\n");
                }
                out.append("  interface ").append(path, path.indexOf('/') + 1, path.indexOf('@'))
                        .append(" {\n");
                if (ends) {
                    for (Component.Declared record : Component.RECORDS) {
                        out.append("    record ").append(record.name()).append(" { ")
                                .append(record.fields().stream()
                                        .map(field -> field.name() + ": " + written(field.held()))
                                        .collect(java.util.stream.Collectors.joining(", ")))
                                .append(" }\n");
                    }
                }
                out.append("    ").append(called).append(": func(").append(takes)
                        .append(": string) -> ").append(answers).append(";\n");
                out.append("  }\n");
            }
            if (held != null) {
                out.append("}\n");
            }
        }
    }

    /**
     * A name Souther wrote, as WIT writes one: escaped, so that it names what it was written for
     * whatever it is. A module or a behavior may be called what WIT has a word for — {@code record},
     * {@code func} — and WIT reads an escaped name as a name, a word of its own included. Every one
     * is escaped and not only those that are words today, since which are is WIT's to add to.
     */
    static String named(String name) {
        return "%" + name;
    }

    /** An interface's path, its name escaped as {@link #named} escapes one. */
    private static String path(String interfaceName) {
        int at = interfaceName.indexOf('/') + 1;
        return interfaceName.substring(0, at) + named(interfaceName.substring(at));
    }

    /** What a field of one of {@link Component#RECORDS} holds, as WIT writes it. */
    private static String written(Component.Held held) {
        return switch (held) {
            case Component.Held.Text text -> "string";
            case Component.Held.Number number -> "u32";
            case Component.Held.Word word -> "u64";
            case Component.Held.OptionalText said -> "option<string>";
            case Component.Held.Optional optional -> "option<" + optional.record() + ">";
        };
    }

    /** What a behavior takes. */
    private static final String TAKES = "arguments";

    /** What a type is read from. */
    private static final String GIVEN = "value";

    /**
     * What every function crosses as, and what a caller does with it. The reasons a call ends for
     * are the runtime's numbers, put in from where they are numbered rather than written again.
     */
    public static final String PREAMBLE = """
            // What a Souther program offers. A behavior is an interface of its own, in a package of
            // its module, and call is its function: it takes the arguments of one call as a JSON
            // array and answers a JSON object: either {"value": ...} or {"issues": [...]}, where an
            // issue names where in the arguments it is about. The decode of an interface under
            // souther:decode takes one value of the type the interface is called after as JSON and
            // answers the same way, an issue naming where in the value it is about. Nothing else
            // crosses — the shape of what goes in and comes back is the model's, and it is written
            // in Souther, not here.
            //
            // Either answer is the ok of a result. Its err is a call the runtime ended, with what a
            // core module's abort record holds: the reason — %s for arguments that are not JSON, %s
            // for a division by zero, and the rest as the runtime's ABI lists them — the descriptor
            // of the type it is about, and the two words the reason carries. %s is a position the
            // model said gets no value; then said is what the model wrote there. %s is a function
            // this component imports answering something other than its behavior's type; then
            // invalid-answer names the behavior and says what is wrong with the answer, as issues
            // naming where in it each is. The instance can be called again after one. A trap is a
            // failure the runtime gave no reason for, or arguments too large for the instance's
            // memory, which fail before the call begins.
            """.formatted(WasmFault.MALFORMED_JSON.code(),
                    WasmAbortMapping.representationOf(AbortKind.DIVISION_BY_ZERO),
                    WasmAbortMapping.representationOf(AbortKind.UNREACHABLE_REACHED),
                    WasmFault.INVALID_HOST_ANSWER.code());

    /**
     * The whole file: what a caller has to know, then the interfaces.
     *
     * @param offering as {@link #of}
     */
    public static String written(Offering offering) {
        return PREAMBLE + "\n" + of(offering);
    }
}
