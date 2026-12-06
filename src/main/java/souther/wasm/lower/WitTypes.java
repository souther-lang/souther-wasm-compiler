package souther.wasm.lower;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import souther.compiler.core.ValueShape;
import souther.compiler.program.CheckedAlternativesForm;
import souther.compiler.program.CheckedBehavior;
import souther.compiler.program.CheckedBoundaryOutput;
import souther.compiler.program.CheckedData;
import souther.compiler.program.CheckedModule;
import souther.compiler.program.CheckedProgram;
import souther.compiler.program.CheckedSignature;
import souther.compiler.types.LeafScalar;
import souther.compiler.types.Type;
import souther.compiler.types.TypeSymbol;
import souther.compiler.types.ValueName;
import souther.wasm.link.Component;
import souther.wasm.link.InterfaceNames;
import souther.wasm.link.TypedOffering;
import souther.wasm.link.WitType;

/**
 * What a program offers, typed: each value as the WIT type it crosses as, read off the checked
 * program as {@link Surface} reads what it writes, and decided nowhere else.
 *
 * <p>Read off the program and not off the descriptors a module is built with. Those are where a
 * value's type is placed in memory for the runtime to read by, made as the module is written; what
 * a program offers is the program's, the same whether a module is written or only its interfaces
 * are.
 *
 * <p>A Souther value is held to more than its WIT type says. A newtype's rules, a set's distinct
 * elements and the text of an amount or a date are checked as they are of a value read from JSON,
 * by the same reading, so what WIT says is the shape and Souther says the rest.
 *
 * <ul>
 *   <li>a product is a {@code record}, a newtype a {@code type} naming what it wraps, and a unit an
 *       {@code enum} of itself alone, where it stands as a value;</li>
 *   <li>a sum that travels as an enumeration is an {@code enum}, and one that travels discriminated
 *       a {@code variant} whose case is named after its type and carries it, a unit carrying
 *       nothing;</li>
 *   <li>a union a behavior answers that nobody named is declared in its module's interface as
 *       the behavior's answer ({@link TypedOffering#answerOf}), apart from every type the model
 *       declares ({@link TypedOffering#declared});</li>
 *   <li>a list and a set are a {@code list}, an optional field an {@code option}, and a map a
 *       {@code list} of {@code tuple}s of a key and a value, since a WIT {@code map} takes no
 *       enumeration as its key and is not yet where every runtime is;</li>
 *   <li>an {@code Int} is an {@code s64}, which is what it is; a {@code Decimal} and the four
 *       temporals are a {@code string}, written as the JSON boundary writes them, since WIT has no
 *       exact decimal and no local date.</li>
 * </ul>
 */
final class WitTypes {

    private final CheckedProgram program;
    private final Map<TypeSymbol.AtModule, WitType.Named> named = new LinkedHashMap<>();
    private final Deque<TypeSymbol.AtModule> pending = new ArrayDeque<>();
    private final Map<String, Map<String, WitType.Declaration>> declared = new LinkedHashMap<>();
    /**
     * The names each module's types interface gives, each to the one thing the program declares
     * that comes to it ({@link InterfaceNames}): a type, or the answer of a behavior nobody named.
     */
    private final Map<String, InterfaceNames> typeNames = new LinkedHashMap<>();
    /**
     * The behaviors whose answer nobody named is declared, by the behavior Souther declared: what
     * an interface calls it is not which behavior it is, and two Souther tells apart may come to
     * one name.
     */
    private final Set<ValueName.Behavior> answersDeclared = new HashSet<>();
    /** Each union a behavior answers that nobody named, by the name it is declared under. */
    private final Map<Type.Union, WitType.Named> unions = new LinkedHashMap<>();
    private @Nullable TypedOffering offering;

    private WitTypes(CheckedProgram program) {
        this.program = program;
    }

    /** The typed offering of {@code program}. */
    static TypedOffering of(CheckedProgram program) {
        return read(program).offering();
    }

    /** The typed offering of {@code program}, and what each type it holds crosses as. */
    static WitTypes read(CheckedProgram program) {
        WitTypes read = new WitTypes(program);
        read.offering = read.offered();
        return read;
    }

    /** What the program offers, typed. */
    TypedOffering offering() {
        return java.util.Objects.requireNonNull(offering);
    }

    /**
     * What a value of a type crosses as: the one account of it, which the typed interfaces are
     * written from and a descriptor is laid out by where it crosses typed. A type a model declares
     * is named, and declared in its module's interface as it is first met.
     *
     * <p>Once the offering is made, nothing more is declared: a type met then that the offering
     * does not name is one the interfaces say nothing of, and laying it out would be laying out a
     * type no caller was told of.
     */
    WitType typeOf(Type type) {
        return typeOf(type, this::laidOutAs);
    }

    /**
     * What a value of a type crosses as, a union nobody named being what {@code unionNamed} names
     * it: the behavior answering it, where an answer is written, and any of the behaviors that
     * answer it, where a value of it is laid out, since each declares it as the same variant.
     */
    private WitType typeOf(Type type, java.util.function.Function<Type.Union, WitType.Named> unionNamed) {
        return switch (type) {
            case Type.Prim primitive -> {
                LeafScalar scalar = LeafScalar.of(primitive);
                if (scalar == null) {
                    throw new NotLowered("a " + primitive + " at a boundary, which no value"
                            + " crosses as");
                }
                yield scalar(scalar);
            }
            case Type.Ref reference -> symbol(reference.name());
            case Type.ListOf list -> new WitType.ListOf(typeOf(list.element(), unionNamed));
            case Type.SetOf set -> new WitType.ListOf(typeOf(set.element(), unionNamed));
            case Type.OptionOf option ->
                    new WitType.OptionOf(typeOf(option.element(), unionNamed));
            // A key is written as text: a primitive key is a string or a temporal, and a named
            // one is what its type is written as.
            case Type.MapOf map ->
                    mapOf(typeOf(map.key(), unionNamed), typeOf(map.value(), unionNamed));
            case Type.Union union -> unionNamed.apply(union);
            default -> throw new IllegalStateException(type + " crosses no typed boundary");
        };
    }

    private TypedOffering offered() {
        Map<String, Map<String, TypedOffering.Function>> behaviors = new LinkedHashMap<>();
        for (CheckedModule module : program.modules()) {
            Map<String, TypedOffering.Function> functions = new LinkedHashMap<>();
            for (CheckedBehavior behavior : module.behaviors()) {
                if (WasmCompiler.publishes(module, behavior)) {
                    functions.put(behavior.name().name(), function(behavior));
                }
            }
            if (!functions.isEmpty()) {
                behaviors.put(module.name(), functions);
            }
        }

        Map<String, Map<String, TypedOffering.Function>> readable = new LinkedHashMap<>();
        for (TypeSymbol.AtModule type : WasmCompiler.decodable(program)) {
            WitType value = symbol(type);
            readable.computeIfAbsent(type.module(), held -> new LinkedHashMap<>())
                    .put(type.name(), new TypedOffering.Function(
                            List.of(new WitType.Field("value", value)), value));
        }

        Map<String, Map<String, TypedOffering.Function>> reached = new LinkedHashMap<>();
        for (CheckedBehavior behavior : WasmCompiler.reachingOut(program)) {
            reached.computeIfAbsent(behavior.name().module(), held -> new LinkedHashMap<>())
                    .put(behavior.name().name(), function(behavior));
        }

        // Each declaration may name another, so the declarations are closed by declaring until
        // nothing new is named.
        while (!pending.isEmpty()) {
            TypeSymbol.AtModule name = pending.poll();
            declare(name.module(), declaration(name));
        }

        Map<String, List<WitType.Declaration>> types = new LinkedHashMap<>();
        declared.forEach((module, byName) -> types.put(module, List.copyOf(byName.values())));
        return new TypedOffering(types, behaviors, readable, reached);
    }

    private TypedOffering.Function function(CheckedBehavior behavior) {
        CheckedSignature signature = behavior.signature();
        List<Type> inputs = signature.takes();
        String written = behavior.name().module() + "." + behavior.name().name();
        // A composition declares no names for what it takes, so each is named for its place.
        InterfaceNames parameters = new InterfaceNames("the parameters of " + written);
        List<String> names = signature.declaredParameters()
                .map(declared -> declared.stream()
                        .map(parameter -> {
                            String parameterWritten = "the parameter " + parameter.name()
                                    + " of " + written;
                            String crossing = InterfaceNames.refusedUnlessWritable(
                                    Component.interfaceName(parameter.name()), parameterWritten);
                            parameters.give(crossing, parameter.name(), parameterWritten);
                            return crossing;
                        })
                        .toList())
                .orElse(null);
        List<WitType.Field> taken = new ArrayList<>();
        for (int i = 0; i < inputs.size(); i++) {
            taken.add(new WitType.Field(
                    names == null ? "argument" + i : names.get(i), typeOf(inputs.get(i))));
        }
        String crossing = InterfaceNames.refusedUnlessWritable(
                Component.interfaceName(behavior.name().name()), written);
        return new TypedOffering.Function(taken,
                output(signature.output(), behavior.name(), crossing));
    }

    /**
     * What a behavior answers. A union nobody named is declared under the behavior's name in its
     * module's types interface, as its cases cross: the leaves its members descend to. Then it is
     * what any type is, which {@link #typeOf} says.
     */
    private WitType output(CheckedBoundaryOutput output, ValueName.Behavior behavior,
            String crossing) {
        unionsIn(output, behavior, crossing);
        WitType.Named own = new WitType.Named(behavior.module(), TypedOffering.answerOf(crossing));
        return typeOf(output.type(), union -> own);
    }

    /**
     * The name a union nobody named is laid out by: the first behavior's that answers it. Any
     * would do, each declaring it as the same variant; what a behavior's signature names it is
     * its own, and does not change when another behavior comes to answer it too.
     */
    private WitType.Named laidOutAs(Type.Union union) {
        WitType.Named name = unions.get(union);
        if (name == null) {
            throw new IllegalStateException(union + " crosses typed, and no behavior answers it");
        }
        return name;
    }

    /**
     * Declares each union an answer holds that nobody named, wherever in it it stands.
     *
     * @param behavior the behavior answering it, which Souther declared
     * @param crossing what an interface calls the behavior
     */
    private void unionsIn(CheckedBoundaryOutput output, ValueName.Behavior behavior,
            String crossing) {
        switch (output) {
            case CheckedBoundaryOutput.Scalar ignored -> {
            }
            case CheckedBoundaryOutput.Nominal ignored -> {
            }
            case CheckedBoundaryOutput.ListOf list -> unionsIn(list.element(), behavior, crossing);
            case CheckedBoundaryOutput.SetOf set -> unionsIn(set.element(), behavior, crossing);
            case CheckedBoundaryOutput.MapOf map -> unionsIn(map.value(), behavior, crossing);
            case CheckedBoundaryOutput.Cases cases -> {
                String module = behavior.module();
                WitType.Named name = new WitType.Named(module, TypedOffering.answerOf(crossing));
                unions.putIfAbsent(cases.type(), name);
                // A behavior offered and reached out for is one behavior, and declares its answer
                // once. Once is told by the behavior Souther declared and not by a name:
                // another behavior that came to the same name is another thing, and is refused
                // rather than read as this answer declared already.
                if (answersDeclared.add(behavior)) {
                    claim(name, behavior, "the answer of " + module + "." + behavior.name());
                    declare(module, alternatives(module + "." + name.name(),
                            name.name(), cases.cases(), cases.representation()));
                }
            }
        }
    }

    private static WitType mapOf(WitType key, WitType value) {
        return new WitType.ListOf(new WitType.TupleOf(List.of(key, value)));
    }

    private WitType.Declaration declaration(TypeSymbol.AtModule name) {
        String called = named.get(name).name();
        String written = name.module() + "." + name.name();
        return switch (program.declaration(name).data()) {
            case CheckedData.Product product -> {
                InterfaceNames names = new InterfaceNames("the record " + written);
                List<WitType.Field> fields = new ArrayList<>();
                for (ValueShape.Field field : product.fields()) {
                    String fieldWritten = "the field " + written + "." + field.name();
                    String crossing = InterfaceNames.refusedUnlessWritable(
                            Component.interfaceName(field.name()), fieldWritten);
                    names.give(crossing, field.name(), fieldWritten);
                    fields.add(new WitType.Field(crossing, typeOf(field.type())));
                }
                yield new WitType.Record(called, fields);
            }
            case CheckedData.Newtype newtype -> new WitType.Alias(called, typeOf(newtype.wrapped()));
            // A unit standing as a value is the one value of its type, which an enum of one case
            // is; as a case of a variant it is nothing, and is not declared for that.
            case CheckedData.Unit ignored -> new WitType.Enumeration(called, List.of(caseName(name)));
            case CheckedData.Sum sum ->
                    alternatives(written, called, sum.cases(), sum.representation());
        };
    }

    /**
     * The cases a union crosses as, each named for its type, refusing two types that come to one
     * case name.
     *
     * @param written the union, as a refusal says it
     */
    private WitType.Declaration alternatives(String written, String name, List<TypeSymbol> cases,
            CheckedAlternativesForm form) {
        InterfaceNames names = new InterfaceNames("the cases of " + written);
        List<String> called = new ArrayList<>();
        for (TypeSymbol each : cases) {
            String crossing = InterfaceNames.refusedUnlessWritable(caseName(each),
                    "the case " + each);
            names.give(crossing, each, "the case " + each);
            called.add(crossing);
        }
        return switch (form) {
            case CheckedAlternativesForm.Enumeration ignored -> new WitType.Enumeration(name, called);
            case CheckedAlternativesForm.Discriminated ignored -> {
                List<WitType.Case> held = new ArrayList<>();
                for (int i = 0; i < cases.size(); i++) {
                    held.add(new WitType.Case(called.get(i), carried(cases.get(i))));
                }
                yield new WitType.Variant(name, held);
            }
        };
    }

    /** What a case of a variant carries: its value, or nothing for a unit. */
    private @Nullable WitType carried(TypeSymbol symbol) {
        if (symbol instanceof TypeSymbol.AtModule declared
                && program.declaration(declared).data() instanceof CheckedData.Unit) {
            return null;
        }
        return symbol(symbol);
    }

    /** What a case is named: its type's name, a primitive's as the language writes it. */
    private static String caseName(TypeSymbol symbol) {
        return switch (symbol) {
            case TypeSymbol.AtModule declared -> Component.interfaceName(declared.name());
            case TypeSymbol.Primitive primitive -> primitive.name().toLowerCase(Locale.ROOT);
            case TypeSymbol.LanguageCase given -> throw new IllegalStateException(
                    given.name() + " stands at a boundary, which the checker refuses");
        };
    }

    /** A type named by its identity, which names its declaration into its module's interface. */
    private WitType symbol(TypeSymbol symbol) {
        return switch (symbol) {
            case TypeSymbol.AtModule declared -> {
                WitType.Named name = named.get(declared);
                if (name == null) {
                    if (offering != null) {
                        throw new IllegalStateException(declared + " crosses typed, and the"
                                + " typed interfaces declare nothing for it");
                    }
                    String written = declared.module() + "." + declared.name();
                    name = new WitType.Named(declared.module(), TypedOffering.declared(
                            InterfaceNames.refusedUnlessWritable(
                                    Component.interfaceName(declared.name()), written)));
                    claim(name, declared, written);
                    named.put(declared, name);
                    pending.add(declared);
                }
                yield name;
            }
            case TypeSymbol.Primitive primitive -> {
                LeafScalar scalar = LeafScalar.of(primitive.primitive());
                if (scalar == null) {
                    throw new NotLowered("a " + primitive.name()
                            + " at a boundary, which no value crosses as");
                }
                yield scalar(scalar);
            }
            case TypeSymbol.LanguageCase given -> throw new IllegalStateException(
                    given.name() + " stands at a boundary, which the checker refuses");
        };
    }

    /**
     * Takes a name of a module's types interface for one thing, refusing one WIT does not write
     * and a second thing: two types, or two behaviors, whose names Souther tells apart and WIT
     * writes as one. A type and a behavior's answer are never one name, by how each starts.
     *
     * @param thing what Souther declared that takes it — a type, or the behavior whose answer it
     *     is — which tells it from every other thing; never a name, which is what two things may
     *     share
     * @param what the same, as a refusal says it
     */
    private void claim(WitType.Named name, Object thing, String what) {
        typeNames.computeIfAbsent(name.module(),
                        module -> new InterfaceNames("the typed interface of " + module))
                .give(InterfaceNames.refusedUnlessWritable(name.name(), what), thing, what);
    }

    private void declare(String module, WitType.Declaration declaration) {
        declared.computeIfAbsent(module, held -> new LinkedHashMap<>())
                .put(declaration.name(), declaration);
    }

    private static WitType scalar(LeafScalar scalar) {
        return switch (scalar) {
            case STRING, DECIMAL, DATE, TIME, DATETIME, INSTANT -> WitType.STRING;
            case INT -> WitType.S64;
            case BOOL -> WitType.BOOL;
        };
    }
}
