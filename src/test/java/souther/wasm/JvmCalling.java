package souther.wasm;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import net.unit8.raoh.Ok;
import net.unit8.raoh.Path;
import net.unit8.raoh.Result;
import net.unit8.raoh.decode.Decoder;
import net.unit8.raoh.encode.Encoder;
import souther.compiler.abort.AbortKind;
import souther.compiler.core.Core;
import souther.compiler.jvm.BehaviorStandIns;
import souther.compiler.jvm.GeneratedClass;
import souther.compiler.jvm.GeneratedClasses;
import souther.compiler.program.CheckedAlternativesForm;
import souther.compiler.program.CheckedBehavior;
import souther.compiler.program.CheckedBoundaryInput;
import souther.compiler.program.CheckedBoundaryOutput;
import souther.compiler.program.CheckedData;
import souther.compiler.program.CheckedImplementation;
import souther.compiler.program.CheckedModule;
import souther.compiler.program.CheckedProgram;
import souther.compiler.types.LeafScalar;
import souther.compiler.types.TypeSymbol;
import souther.compiler.types.ValueName;
import souther.runtime.ConstraintViolation;
import souther.runtime.EnsuresFailure;
import souther.runtime.UnreachableReached;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A case made on the classes the JVM backend writes for its model, as a Java caller makes it.
 *
 * <p>The behavior called is built the way Java builds one: through the {@code bind} or {@code of}
 * its interface carries, handed what it requires in the order the program says its constructor
 * takes them ({@link CheckedBehavior#requirements}). A requirement with a body or written as stages
 * is built the same way, so the generated code of every behavior on the way is what runs. Only a
 * behavior a host implements is answered from the case, by the stand-in Souther builds for it
 * ({@link BehaviorStandIns}): a subclass of the base the JVM wrote for it, which is what a Java host
 * writes. Nothing here checks what a behavior ensures: that is what
 * the generated code is held to, and a runner that checked it would hide a backend that stopped.
 *
 * <p>A value crosses as the boundary says of the place it stands in, not as its class says: an
 * argument or an answer of a declared type through that type's own codec, and an answer of an
 * anonymous union through the encoder written for that behavior's union, which is the one that
 * writes the case it is. A shape no case here needs is refused, so a fixture that grows one fails
 * here until this reads it; {@code conformance/behaviors/README.md} says which shapes a case may
 * state.
 *
 * <p>How a call ended is read off what the runtime carries and what the program can end for, never
 * off a message: a {@link ConstraintViolation} whose failure says which rule was not held is that
 * rule's {@link AbortKind}, an {@link UnreachableReached} is its own, and a violation carrying no
 * failure is the one such reason the program holds ({@link #refusing}). Anything else came from this
 * runner or from a class that would not link, and is thrown as it stands rather than read as the
 * program refusing.
 */
final class JvmCalling implements BehaviorCases.Calling {

    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    /** What the runtime ends a run for with a violation that carries no failure. */
    private static final Set<AbortKind> WITHOUT_A_FAILURE = Set.of(AbortKind.DIVISION_BY_ZERO,
            AbortKind.REQUIRED_FORM_HAS_NO_PLACE, AbortKind.INVALID_BOUNDS);

    private final CheckedProgram program;
    private final Compiled.Defined loader;

    private JvmCalling(CheckedProgram program, Compiled.Defined loader) {
        this.program = program;
        this.loader = loader;
    }

    static JvmCalling of(List<String> sources) {
        return new JvmCalling(Compiled.program(sources), Compiled.jvmClasses(sources));
    }

    @Override
    public BehaviorCases.Outcome call(String behavior, JsonNode arguments, JsonNode host) {
        CheckedBehavior called = behaviorOf(behavior);
        if (!(called.implementation() instanceof CheckedImplementation.Body
                || called.implementation() instanceof CheckedImplementation.Composed)) {
            // A call to what a host implements is the Java caller calling Java, and crosses into
            // nothing the JVM wrote: no case shared by every backend makes one.
            throw new AssertionError(behavior + " is " + called.implementation()
                    + ", and a case every backend answers calls a behavior Souther implements");
        }
        Object instance;
        Object[] handed;
        Method apply;
        try {
            instance = built(called, host);
            apply = BehaviorStandIns.appliedBy(interfaceOf(called.name()));
            apply.setAccessible(true);
            handed = argumentsOf(called, arguments);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(behavior + " could not be built as the JVM wrote it", e);
        }
        Object answer;
        try {
            answer = apply.invoke(instance, handed);
        } catch (InvocationTargetException e) {
            return endedBy(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(behavior + " could not be applied", e);
        }
        ObjectNode document = JSON.createObjectNode();
        document.set("value", written(called, answer));
        return new BehaviorCases.Outcome.Answered(document);
    }

    /**
     * What a call that threw ended with, where the runtime says it: an {@link EnsuresFailure}, an
     * {@code unreachable} reached, or an operation that refused to finish ({@link #refusing}). A
     * failure of another kind is thrown as it stands until a case asks this to read it.
     */
    private BehaviorCases.Outcome endedBy(Throwable thrown) {
        if (thrown instanceof ConstraintViolation violation) {
            if (violation.failure() instanceof EnsuresFailure) {
                return new BehaviorCases.Outcome.Ended(AbortKind.ENSURES_NOT_HELD.name());
            }
            if (violation.failure() == null) {
                return new BehaviorCases.Outcome.Ended(refusing(violation).name());
            }
        }
        if (thrown instanceof UnreachableReached) {
            return new BehaviorCases.Outcome.Ended(AbortKind.UNREACHABLE_REACHED.name());
        }
        if (thrown instanceof RuntimeException unchecked) {
            throw unchecked;
        }
        if (thrown instanceof Error error) {
            throw error;
        }
        throw new IllegalStateException(thrown);
    }

    /**
     * The reason a violation that carries no failure ended the call for. The runtime throws one for
     * each of {@link #WITHOUT_A_FAILURE} and says which in its message alone, so it is read off the
     * program: the one of them that anything the program holds can end a run for. A program that can
     * end for two of them is refused, since nothing here could tell which this was.
     */
    private AbortKind refusing(ConstraintViolation violation) {
        Set<AbortKind> possible = EnumSet.noneOf(AbortKind.class);
        for (CheckedModule module : program.modules()) {
            List<Core> held = new ArrayList<>();
            module.helpers().forEach(helper -> held.add(helper.body()));
            module.values().forEach(value -> held.add(value.body()));
            for (CheckedBehavior behavior : module.behaviors()) {
                if (behavior.implementation() instanceof CheckedImplementation.Body body) {
                    held.add(body.body());
                }
            }
            held.forEach(root -> Core.forEachDistinctNode(root,
                    node -> possible.addAll(program.abortsAt(node).kinds())));
        }
        possible.retainAll(WITHOUT_A_FAILURE);
        if (possible.size() != 1) {
            throw new AssertionError("a call that ended for one of " + possible
                    + ", which the JVM does not say", violation);
        }
        return possible.iterator().next();
    }

    /**
     * {@code behavior} as Java builds it: from its interface's {@code bind}, handed each requirement
     * built in turn, or its {@code of} where it requires nothing; or, for one a host implements, the
     * host's answer from the case.
     */
    private Object built(CheckedBehavior behavior, JsonNode host)
            throws ReflectiveOperationException {
        return switch (behavior.implementation()) {
            case CheckedImplementation.Injected _ -> hostFor(behavior, host);
            case CheckedImplementation.Body _, CheckedImplementation.Composed _ -> {
                List<Object> requirements = new ArrayList<>();
                for (ValueName.Behavior required : behavior.requirements()) {
                    requirements.add(built(behaviorOf(required), host));
                }
                Method factory = factoryOf(interfaceOf(behavior.name()), requirements.isEmpty());
                yield factory.invoke(null, requirements.toArray());
            }
            case CheckedImplementation.Unwritten _, CheckedImplementation.ImplementedElsewhere _ ->
                    throw new AssertionError(behavior.name() + " is " + behavior.implementation()
                            + ", which no case here calls through");
        };
    }

    /** The static factory a Java caller builds a behavior with: {@code of} or the one {@code bind}. */
    private static Method factoryOf(Class<?> face, boolean requiresNothing)
            throws NoSuchMethodException {
        String name = requiresNothing ? "of" : "bind";
        List<Method> factories = Arrays.stream(face.getDeclaredMethods())
                .filter(m -> m.getName().equals(name) && Modifier.isStatic(m.getModifiers()))
                .toList();
        if (factories.size() != 1) {
            throw new NoSuchMethodException(face.getName() + " declares " + factories.size()
                    + " static " + name + ", where a behavior's interface declares one");
        }
        Method factory = factories.getFirst();
        factory.setAccessible(true);
        return factory;
    }

    /**
     * A host's implementation of {@code behavior}: the subclass of its base answering what the case
     * says, read as the behavior answers it when, and only when, the generated code calls it.
     */
    private Object hostFor(CheckedBehavior behavior, JsonNode host)
            throws ReflectiveOperationException {
        Class<?> base = interfaceOf(behavior.name());
        String named = behavior.name().module() + "." + behavior.name().name();
        Function<Object[], Object> answers = ignored -> {
            JsonNode answer = host == null ? null : host.get(named);
            if (answer == null) {
                throw new AssertionError("the case gives no answer for " + named);
            }
            return answerOf(behavior, answer);
        };
        GeneratedClass.BehaviorInterface of = new GeneratedClass.BehaviorInterface(
                behavior.name().module(), behavior.name().name());
        // Defined once beside the classes the JVM wrote, in their loader, where a base its module
        // does not expose can be extended. It holds no answer of its own, so one class serves
        // every case.
        return loader.beside(BehaviorStandIns.nameOf(of).binaryName(),
                        () -> BehaviorStandIns.imageOf(of, base).bytes())
                .getConstructor(Function.class).newInstance(answers);
    }

    private Object[] argumentsOf(CheckedBehavior behavior, JsonNode arguments)
            throws ReflectiveOperationException {
        List<CheckedBoundaryInput> inputs = behavior.signature().inputs();
        if (arguments.size() != inputs.size()) {
            throw new AssertionError(behavior.name() + " takes " + inputs.size()
                    + " arguments, and the case hands " + arguments.size());
        }
        Object[] handed = new Object[inputs.size()];
        for (int i = 0; i < handed.length; i++) {
            handed[i] = switch (inputs.get(i)) {
                case CheckedBoundaryInput.Scalar(LeafScalar scalar) ->
                        scalarOf(scalar, arguments.get(i));
                case CheckedBoundaryInput.Nominal(TypeSymbol type) ->
                        decoded(type, arguments.get(i));
                default -> throw new AssertionError("an argument of " + inputs.get(i).type()
                        + ", which no case here hands yet");
            };
        }
        return handed;
    }

    /** What a host answers, as {@code behavior} answers it. */
    private Object answerOf(CheckedBehavior behavior, JsonNode answer) {
        CheckedBoundaryOutput output = behavior.signature().output();
        try {
            return switch (output) {
                case CheckedBoundaryOutput.Scalar(LeafScalar scalar) -> scalarOf(scalar, answer);
                case CheckedBoundaryOutput.Nominal(TypeSymbol type) -> decoded(type, answer);
                case CheckedBoundaryOutput.Cases cases ->
                        caseOf(behavior.name().module(), cases, answer);
                default -> throw new AssertionError("an answer of " + output.type()
                        + ", which no case here gives yet");
            };
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("the JVM wrote no codec for " + output.type(), e);
        }
    }

    /**
     * The case of an anonymous union {@code answer} is: the leaf its tag names, read by that leaf's
     * own decoder from the object the tag stands in. Only a product {@code unionModule}, the module
     * the union is written in, declares is the union's value as it stands; any other leaf is reached
     * through a bridge, which no case here needs, and is refused.
     */
    private Object caseOf(String unionModule, CheckedBoundaryOutput.Cases cases, JsonNode answer)
            throws ReflectiveOperationException {
        if (!(cases.representation() instanceof CheckedAlternativesForm.Discriminated form)) {
            throw new AssertionError("an answer of " + cases.type()
                    + " written as an enumeration, which no case here gives yet");
        }
        String tag = answer.path(form.tagKey()).asString(null);
        TypeSymbol leaf = cases.cases().stream().filter(each -> each.name().equals(tag))
                .findFirst()
                .orElseThrow(() -> new AssertionError(answer + " is no case of " + cases.type()));
        if (!(leaf instanceof TypeSymbol.AtModule at) || !at.module().equals(unionModule)) {
            throw new AssertionError("a case " + leaf + " declared outside " + unionModule
                    + ", which reaches the union through a bridge no case here gives yet");
        }
        if (!(dataOf(leaf) instanceof CheckedData.Product)) {
            throw new AssertionError("a case " + leaf + " that is not a product, which no case"
                    + " here gives yet");
        }
        ObjectNode contents = ((ObjectNode) answer).deepCopy();
        contents.remove(form.tagKey());
        return decoded(leaf, contents);
    }

    private CheckedData dataOf(TypeSymbol type) {
        for (CheckedModule module : program.modules()) {
            for (CheckedData data : module.data()) {
                if (data.name().equals(type)) {
                    return data;
                }
            }
        }
        throw new AssertionError(type + " is declared nowhere in the model");
    }

    @SuppressWarnings("unchecked")
    private Object decoded(TypeSymbol type, JsonNode written) throws ReflectiveOperationException {
        Decoder<JsonNode, ?> decoder = (Decoder<JsonNode, ?>) GeneratedClasses
                .load(loader, new GeneratedClass.Codec(new GeneratedClass.Value(type)))
                .getMethod("jsonDecoder").invoke(null);
        Result<?> read = decoder.decode(written, Path.ROOT);
        if (!(read instanceof Ok<?> ok)) {
            throw new AssertionError(written + " is no " + type + ": " + read);
        }
        return ok.value();
    }

    private static Object scalarOf(LeafScalar scalar, JsonNode written) {
        return switch (scalar) {
            case INT -> {
                if (!written.isIntegralNumber()) {
                    throw new AssertionError(written + " is no Int");
                }
                yield written.asLong();
            }
            default -> throw new AssertionError("a " + scalar + ", which no case here hands yet");
        };
    }

    /** What {@code behavior} answered, written as its boundary writes it. */
    private JsonNode written(CheckedBehavior behavior, Object answer) {
        CheckedBoundaryOutput output = behavior.signature().output();
        Object encoded;
        try {
            encoded = switch (output) {
                case CheckedBoundaryOutput.Scalar(LeafScalar scalar)
                        when scalar == LeafScalar.INT -> answer;
                case CheckedBoundaryOutput.Nominal(TypeSymbol type) ->
                        encoded(new GeneratedClass.Value(type), answer);
                case CheckedBoundaryOutput.Cases _ -> encoded(new GeneratedClass.BehaviorResult(
                        behavior.name().module(), behavior.name().name()), answer);
                default -> throw new AssertionError("an answer of " + output.type()
                        + ", which no case here reads yet");
            };
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("the JVM wrote no encoder for " + output.type(), e);
        }
        // Read back from its text, so a number is the node a fixture's number is.
        return JSON.readTree(JSON.writeValueAsString(encoded));
    }

    @SuppressWarnings("unchecked")
    private Object encoded(GeneratedClass.Encodable type, Object value)
            throws ReflectiveOperationException {
        Method factory = GeneratedClasses.load(loader, new GeneratedClass.Codec(type)).getMethod("encoder");
        factory.setAccessible(true);
        return ((Encoder<Object, ?>) factory.invoke(null)).encode(value);
    }

    private Class<?> interfaceOf(ValueName.Behavior behavior) throws ClassNotFoundException {
        return GeneratedClasses.load(loader,
                new GeneratedClass.BehaviorInterface(behavior.module(), behavior.name()));
    }

    private CheckedBehavior behaviorOf(String qualified) {
        int dot = qualified.lastIndexOf('.');
        return behaviorOf(new ValueName.Behavior(qualified.substring(0, dot),
                qualified.substring(dot + 1)));
    }

    private CheckedBehavior behaviorOf(ValueName.Behavior name) {
        for (CheckedModule module : program.modules()) {
            if (module.name().equals(name.module())) {
                return module.behavior(name);
            }
        }
        throw new AssertionError("no module " + name.module() + " in the model");
    }
}
