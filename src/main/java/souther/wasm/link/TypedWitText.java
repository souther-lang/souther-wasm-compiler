package souther.wasm.link;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import souther.compiler.abort.AbortKind;
import souther.wasm.abi.WasmAbortMapping;
import souther.wasm.abi.WasmFault;

/**
 * What a program offers as typed interfaces, written out as a reader of interfaces reads it.
 *
 * <p>Written from the {@link TypedOffering} a component offering them is built from, and never from
 * the component, for the reason {@link WitText} gives. Every name is escaped as {@link WitText}
 * escapes one, since a model may name a type or a field what WIT has a word for.
 */
public final class TypedWitText {

    private TypedWitText() {
    }

    /** The interfaces a program offers and has to be given, as a reader reads them. */
    public static String of(TypedOffering offering) {
        StringBuilder out = new StringBuilder("package root:component;\n\nworld program {\n");
        for (String module : offering.types().keySet()) {
            out.append("  import ").append(path(TypedOffering.typesOf(module))).append(";\n");
        }
        named(out, "  import ", TypedOffering.REACHED, offering.reached());
        named(out, "  export ", TypedOffering.PROGRAM, offering.behaviors());
        named(out, "  export ", TypedOffering.DECODE, offering.readable());
        out.append("}\n");

        if (!offering.types().isEmpty()) {
            out.append("\npackage ").append(TypedOffering.TYPES).append('@')
                    .append(TypedOffering.VERSION).append(" {\n");
            for (Map.Entry<String, List<WitType.Declaration>> module
                    : offering.types().entrySet()) {
                out.append("  interface ").append(named(Component.writable(module.getKey())))
                        .append(" {\n");
                List<WitType> naming = new ArrayList<>();
                module.getValue().forEach(each -> naming.addAll(TypedOffering.holds(each)));
                uses(out, TypedOffering.used(module.getKey(), true, naming), true);
                module.getValue().forEach(each -> declaration(out, each, module.getKey()));
                out.append("  }\n");
            }
            out.append("}\n");
        }
        functions(out, TypedOffering.REACHED, offering.reached(), TypedOffering.CALL, false);
        functions(out, TypedOffering.PROGRAM, offering.behaviors(), TypedOffering.CALL, true);
        functions(out, TypedOffering.DECODE, offering.readable(), TypedOffering.READ, true);
        return out.toString();
    }

    /** Each interface of one kind, as the world names it. */
    private static void named(StringBuilder out, String how, String held,
            Map<String, Map<String, TypedOffering.Function>> modules) {
        modules.forEach((module, functions) -> functions.keySet().forEach(declared ->
                out.append(how).append(path(TypedOffering.interfaceOf(held, module, declared)))
                        .append(";\n")));
    }

    /** What every function crosses as, and what a caller does with it. */
    public static final String PREAMBLE = """
            // What a Souther program offers, typed. A behavior is an interface of its own, in a
            // package of its module, and call is its function: it takes its arguments as the
            // types its signature names and answers the type it answers, as the ok of a result. A
            // module's types interface calls a type the model declares t- and its name, and the
            // union a behavior answers that nobody named b-, the behavior and -result; a type of
            // another interface is called m, how many words its module's name is, the module and
            // what it is called there. The err of a call is a refusal: issues, where what it was
            // handed is of the right shape and breaks a rule Souther holds the value to, each
            // naming where in the arguments it is; or ended, a call the runtime ended, with what a
            // core module's abort record holds: the reason, the descriptor and the two words, and
            // for reason %s the words the model wrote as said. The decode of an interface under
            // souther:typed-decode takes one value of the type the interface is called after and
            // answers it back, or the same refusal. What a program reaches out for answers its
            // behavior's type, and an answer that breaks one of the type's rules ends the call
            // with reason %s, whose invalid-answer names the behavior and says what is wrong as
            // issues.
            //
            // An amount and a date cross as the text the JSON boundary writes them as, and a map
            // as a list of its entries. An issue's meta is JSON text: what it holds depends on its
            // code.
            """.formatted(WasmAbortMapping.representationOf(AbortKind.UNREACHABLE_REACHED),
                    WasmFault.INVALID_HOST_ANSWER.code());

    /** The whole file: what a caller has to know, then the interfaces. */
    public static String written(TypedOffering offering) {
        return PREAMBLE + "\n" + of(offering);
    }

    /** A package for each module of one kind, and in it an interface for each function. */
    private static void functions(StringBuilder out, String held,
            Map<String, Map<String, TypedOffering.Function>> modules, String called,
            boolean refuses) {
        for (Map.Entry<String, Map<String, TypedOffering.Function>> module : modules.entrySet()) {
            out.append("\npackage ").append(held).append('-')
                    .append(Component.writable(module.getKey())).append('@')
                    .append(TypedOffering.VERSION).append(" {\n");
            for (Map.Entry<String, TypedOffering.Function> each : module.getValue().entrySet()) {
                TypedOffering.Function function = each.getValue();
                String path = path(TypedOffering.interfaceOf(held, module.getKey(), each.getKey()));
                out.append("  interface ")
                        .append(path, path.indexOf('/') + 1, path.indexOf('@')).append(" {\n");
                uses(out, TypedOffering.used(module.getKey(), false, TypedOffering.holds(function)),
                        false);
                if (refuses) {
                    TypedOffering.PROTOCOL.forEach(declared -> declaration(out, declared, null));
                }
                String answers = type(refuses ? function.refusing() : function.answers(), null);
                out.append("    ").append(named(called)).append(": func(")
                        .append(function.parameters().stream()
                                .map(parameter -> named(parameter.name()) + ": "
                                        + type(parameter.type(), null))
                                .collect(Collectors.joining(", ")))
                        .append(") -> ").append(answers).append(";\n");
                out.append("  }\n");
            }
            out.append("}\n");
        }
    }

    /**
     * Each type of another interface an interface uses, under the name it calls it there. A types
     * interface names another by its name alone: the two are in one package, and a package that
     * names itself by its path is read as depending on itself.
     */
    private static void uses(StringBuilder out, Map<String, Set<String>> used, boolean amongTypes) {
        for (Map.Entry<String, Set<String>> from : used.entrySet()) {
            out.append("    use ")
                    .append(amongTypes ? named(Component.writable(from.getKey()))
                            : path(TypedOffering.typesOf(from.getKey())))
                    .append(".{")
                    .append(from.getValue().stream()
                            .map(name -> named(name) + " as " + named(TypedOffering.usedAs(
                                    new WitType.Named(from.getKey(), name))))
                            .collect(Collectors.joining(", ")))
                    .append("};\n");
        }
    }

    /**
     * A declaration, as the interface holding it writes it.
     *
     * @param own the module whose types interface this is, or {@code null} where the interface
     *     declares none of a module's types and uses every one it names
     */
    private static void declaration(StringBuilder out, WitType.Declaration declaration,
            String own) {
        String name = named(declaration.name());
        switch (declaration) {
            case WitType.Record record -> out.append("    record ").append(name).append(" { ")
                    .append(record.fields().stream()
                            .map(field -> named(field.name()) + ": " + type(field.type(), own))
                            .collect(Collectors.joining(", ")))
                    .append(" }\n");
            case WitType.Variant variant -> out.append("    variant ").append(name).append(" { ")
                    .append(variant.cases().stream()
                            .map(each -> each.carries() == null
                                    ? named(each.name())
                                    : named(each.name()) + "(" + type(each.carries(), own) + ")")
                            .collect(Collectors.joining(", ")))
                    .append(" }\n");
            case WitType.Enumeration enumeration -> out.append("    enum ").append(name)
                    .append(" { ")
                    .append(enumeration.cases().stream().map(TypedWitText::named)
                            .collect(Collectors.joining(", ")))
                    .append(" }\n");
            case WitType.Alias alias -> out.append("    type ").append(name).append(" = ")
                    .append(type(alias.of(), own)).append(";\n");
        }
    }

    /** A type, as an interface writes it: one it uses by the name it uses it under. */
    private static String type(WitType type, String own) {
        return switch (type) {
            case WitType.Primitive primitive -> primitive.name();
            case WitType.ListOf list -> "list<" + type(list.element(), own) + ">";
            case WitType.OptionOf option -> "option<" + type(option.present(), own) + ">";
            case WitType.ResultOf result ->
                    "result<" + type(result.ok(), own) + ", " + type(result.err(), own) + ">";
            case WitType.TupleOf tuple -> "tuple<" + tuple.members().stream()
                    .map(member -> type(member, own)).collect(Collectors.joining(", ")) + ">";
            case WitType.Named name -> named(name.module() == null || name.module().equals(own)
                    ? name.name() : TypedOffering.usedAs(name));
        };
    }

    /** An interface's path as WIT writes it: the interface's name escaped, as any name is. */
    private static String path(String versioned) {
        int name = versioned.indexOf('/') + 1;
        int version = versioned.indexOf('@');
        return versioned.substring(0, name) + named(versioned.substring(name, version))
                + versioned.substring(version);
    }

    private static String named(String name) {
        return WitText.named(name);
    }
}
