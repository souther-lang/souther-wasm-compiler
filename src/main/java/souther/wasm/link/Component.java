package souther.wasm.link;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import souther.wasm.abi.RuntimeAbi;
import souther.wasm.emit.ComponentWriter;
import souther.wasm.emit.WasmWriter;

/**
 * A linked core module wrapped as a component, exporting one interface per behavior a module
 * offers and per type a caller may read, in a package of the module.
 *
 * <p>A behavior crosses as {@code func(arguments: string) -> result<string, ended>}. The string is
 * the same envelope the core export answers with, and the same one the other backend's boundary
 * writes. What the component adds is who owns the memory it crosses in: the host lowers the
 * argument through {@code cabi_realloc} and reads the answer out of an area in this memory, and the
 * post-return says when the whole of it goes back. That is the bracket the core module left to a
 * caller to keep, moved to where the format states it.
 *
 * <p>A call the runtime ended answers {@code err}, with the whole abort record: the reason, the
 * descriptor and both words, and for a position the model said gets no value the words it wrote,
 * as {@code said}. A core module traps there and its host reads the record out of its memory
 * afterwards, which a component cannot offer: an instance that has trapped cannot be asked
 * anything again. So the component's link ends such a call by a throw the lifted function catches
 * ({@link Linker}), and what it answers is read from the record, which is the one place it is
 * kept. Writing the outcome hands nothing out,
 * so a call that ended for want of room is answered too. A trap the runtime gave no reason for is
 * not caught and stays a trap.
 *
 * <p>A call that ended because what a host answered for a behavior it supplies was not of the
 * behavior's type says more than its reason: its {@code invalid-answer} names the behavior and
 * carries the issues, as a call the boundary refused carries its own. Both were written before the
 * call was left, and the record says where.
 *
 * <p>An argument that does not fit in memory is not a call that ended. The host lowers it through
 * {@code cabi_realloc} before the lifted function runs, and the component model lets a realloc
 * answer a place or fail the call, nothing else; so the call never begins, and the host is told
 * it failed as it would be of a trap.
 *
 * <p>A type a module publishes is read through a function of its own, {@code func(value: string)
 * -> result<string, ended>}, which answers what the core module's {@code __souther_decode} answers
 * for it. Those functions are an interface per module too, under a package of their own.
 *
 * <p>A name crosses as the interface names it. A Souther behavior is written in one convention and
 * a component export in another, so the two are not the same string — and where two behaviors of a
 * module would come to one name, this refuses rather than exporting one of them twice.
 */
public final class Component {

    /** The namespace and package a Souther program's interfaces are named under. */
    private static final String UNDER = "souther:program";

    /** The namespace and package what a program reaches out for is asked for under. */
    private static final String ASKED = "souther:reached";

    /** The namespace and package the types a caller may read a value of are read under. */
    private static final String READ_UNDER = "souther:decode";

    /**
     * The version the three packages are at: the version of how a call crosses as JSON and of
     * where its interface is, which is this backend's to move, and not of any model's behaviors,
     * which are the model's. A component built to another version names other interfaces, so
     * what was written against one is told at once that it is handed the other.
     */
    public static final String VERSION = "0.1.0";

    /** What the one function of a behavior's interface is called, whatever the behavior is. */
    public static final String CALL = "call";

    /** What the one function of the interface a type is read in is called, whatever the type is. */
    public static final String READ = "decode";

    /** What a behavior crosses as, taking the call's arguments and answering the envelope. */
    private static final String TAKES = "arguments";

    /** What a type is read through, taking the one value and answering the envelope. */
    private static final String GIVEN = "value";

    /** What every offered function answers when the call ended rather than answered. */
    public static final String ENDED = "ended";

    /** The first field of {@link #ENDED}: the reason the abort record holds. */
    public static final String REASON = "reason";

    /** A field of {@link #ENDED}: the descriptor the abort record holds, or zero. */
    public static final String DESCRIPTOR = "descriptor";

    /** A field of {@link #ENDED}: the record's first word, whatever the reason means by it. */
    public static final String AUX0 = "aux0";

    /** A field of {@link #ENDED}: the record's second word. */
    public static final String AUX1 = "aux1";

    /**
     * A field of {@link #ENDED}: the words the model wrote where it said a position gets no value,
     * for {@code UNREACHABLE_REACHED}, and nothing for any other reason.
     */
    public static final String SAID = "said";

    /**
     * The last field of {@link #ENDED}, and the record it holds where it holds one: what a host
     * answered for a behavior it supplies that is not a value of the behavior's type. Only for
     * {@code INVALID_HOST_ANSWER}, and nothing for any other reason.
     */
    public static final String INVALID_ANSWER = "invalid-answer";

    /** The first field of {@link #INVALID_ANSWER}: the behavior, as its export is named. */
    public static final String BEHAVIOR = "behavior";

    /**
     * The second field of {@link #INVALID_ANSWER}: what is wrong with the answer, written as the
     * issues of a call the boundary refused are, at paths from the answer's root.
     */
    public static final String ISSUES = "issues";

    /**
     * The records an interface whose functions can end declares, each after the ones it names.
     *
     * <p>The one place they are written. The component's types are declared from this, the WIT a
     * reader of interfaces is handed is written from it. Beside them an interface holds its one
     * function, {@link #CALL} or {@link #READ}, and nothing a model named.
     */
    public static final List<Declared> RECORDS = List.of(
            new Declared(INVALID_ANSWER, List.of(
                    new Field(BEHAVIOR, new Held.Text()), new Field(ISSUES, new Held.Text()))),
            new Declared(ENDED, List.of(
                    new Field(REASON, new Held.Number()),
                    new Field(DESCRIPTOR, new Held.Number()),
                    new Field(AUX0, new Held.Word()),
                    new Field(AUX1, new Held.Word()),
                    new Field(SAID, new Held.OptionalText()),
                    new Field(INVALID_ANSWER, new Held.Optional(INVALID_ANSWER)))));

    /** A record an interface declares: its name, and its fields in order. */
    public record Declared(String name, List<Field> fields) {
    }

    /** A field of a {@link Declared} record. */
    public record Field(String name, Held held) {
    }

    /** What a field of a {@link Declared} record holds. */
    public sealed interface Held {

        /** A {@code string}. */
        record Text() implements Held {
        }

        /** A {@code u32}. */
        record Number() implements Held {
        }

        /** A {@code u64}. */
        record Word() implements Held {
        }

        /** An {@code option<string>}. */
        record OptionalText() implements Held {
        }

        /** An {@code option} of a record declared before the one holding it. */
        record Optional(String record) implements Held {
        }
    }

    private Component() {
    }

    /**
     * Wraps a linked core module as a component.
     *
     * @param core the linked core module
     * @param behaviors every behavior's core export name, by the module that declares it, in the
     *     order the program declares them
     * @return the component
     */
    public static byte[] around(byte[] core, Map<String, Map<String, String>> behaviors) {
        return around(core, Offering.ofBehaviors(behaviors));
    }

    /**
     * Wraps a linked core module as a component offering what a program offers and asking for what
     * it reaches out for.
     *
     * @param core the linked core module
     * @param offering what the program offers and has to be given
     * @return the component
     */
    public static byte[] around(byte[] core, Offering offering) {
        List<Reach> reaches = offering.reaches();
        Aliases aliases = new Aliases(PROGRAM);
        List<byte[]> lifts = new ArrayList<>();
        List<byte[]> exports = new ArrayList<>();
        List<byte[]> instances = new ArrayList<>();

        int memory = aliases.coreMemory(RuntimeAbi.MEMORY);
        int realloc = aliases.coreFunc(RuntimeAbi.CANONICAL_REALLOC);
        int afterwards = aliases.coreFunc(Lifted.POST_RETURN);

        List<byte[]> types = new ArrayList<>();
        // Each offered function is lifted once and is the one function of an instance, so the
        // two are numbered alike.
        int made = 0;
        for (Map.Entry<String, Map<String, String>> module : offering.behaviors().entrySet()) {
            for (Map.Entry<String, String> behavior : module.getValue().entrySet()) {
                Ending ending = Ending.declared(types, TAKES);
                lifts.add(ComponentWriter.canonLiftMemoryReallocUtf8PostReturn(
                        aliases.coreFunc(Lifted.wrapping(behavior.getValue())), ending.function(),
                        memory, realloc, afterwards));
                instances.add(ComponentWriter.componentInstanceFromTypesAndFuncs(
                        ending.named(), List.of(Map.entry(CALL, made))));
                exports.add(ComponentWriter.exportInstance(
                        offeredAs(module.getKey(), behavior.getKey()), made++));
            }
        }
        for (Map.Entry<String, Map<String, String>> module : offering.readable().entrySet()) {
            for (Map.Entry<String, String> type : module.getValue().entrySet()) {
                Ending ending = Ending.declared(types, GIVEN);
                lifts.add(ComponentWriter.canonLiftMemoryReallocUtf8PostReturn(
                        aliases.coreFunc(Lifted.reading(type.getValue())), ending.function(),
                        memory, realloc, afterwards));
                instances.add(ComponentWriter.componentInstanceFromTypesAndFuncs(
                        ending.named(), List.of(Map.entry(READ, made))));
                exports.add(ComponentWriter.exportInstance(
                        readAs(module.getKey(), type.getKey()), made++));
            }
        }

        ComponentWriter out = new ComponentWriter();
        instantiated(out, core, reaches.size(),
                reaches.isEmpty() ? null : ReachingOut.fillingTheTable(reaches.size()));
        List<byte[]> taken = new ArrayList<>(aliases.written());
        if (!reaches.isEmpty()) {
            taken.add(ComponentWriter.aliasCoreTable(HOST, ReachingOut.TABLE));
        }
        out.rawSection(ComponentWriter.SEC_ALIAS, ComponentWriter.vec(taken));
        int asked = types.size();
        if (!reaches.isEmpty()) {
            types.add(ASKED_FOR);
        }
        out.rawSection(ComponentWriter.SEC_TYPE, ComponentWriter.vec(types));
        out.rawSection(ComponentWriter.SEC_CANON, ComponentWriter.vec(lifts));
        out.rawSection(ComponentWriter.SEC_INSTANCE, ComponentWriter.vec(instances));
        if (!reaches.isEmpty()) {
            reachOut(out, reaches, asked, made, aliases.taken(), memory, realloc);
        }
        out.rawSection(ComponentWriter.SEC_EXPORT, ComponentWriter.vec(exports));
        return out.toByteArray();
    }

    /**
     * The types one interface's functions are lifted as: {@link #ENDED}, the result whose
     * {@code err} it is, and the function answering that result.
     *
     * <p>Declared once per interface, and not once for the component. An interface exports the
     * record its functions name, and a type exported by two interfaces is one type re-exported
     * under a second name, which a reader of interfaces cannot write down as the record each of
     * them declares.
     *
     * @param records where each of {@link #RECORDS} is in the component's type section, in order
     * @param function where the function type is
     */
    private record Ending(Map<String, Integer> records, int function) {

        /** Declares them, for functions taking one string under {@code takes}. */
        static Ending declared(List<byte[]> types, String takes) {
            byte[] string = ComponentWriter.valTypePrim(ComponentWriter.VT_STRING);
            Map<String, Integer> records = new LinkedHashMap<>();
            for (Declared record : RECORDS) {
                List<String> names = new ArrayList<>();
                List<byte[]> held = new ArrayList<>();
                for (Field field : record.fields()) {
                    names.add(field.name());
                    held.add(switch (field.held()) {
                        case Held.Text text -> string;
                        case Held.Number number -> ComponentWriter.valTypePrim(ComponentWriter.VT_U32);
                        case Held.Word word -> ComponentWriter.valTypePrim(ComponentWriter.VT_U64);
                        case Held.OptionalText said -> {
                            types.add(ComponentWriter.definedOptionOf(string));
                            yield ComponentWriter.valTypeIndex(types.size() - 1);
                        }
                        case Held.Optional optional -> {
                            types.add(ComponentWriter.definedOptionOf(
                                    ComponentWriter.valTypeIndex(records.get(optional.record()))));
                            yield ComponentWriter.valTypeIndex(types.size() - 1);
                        }
                    });
                }
                records.put(record.name(), types.size());
                types.add(ComponentWriter.definedRecordOf(names, held));
            }
            types.add(ComponentWriter.definedResultOf(
                    string, ComponentWriter.valTypeIndex(records.get(ENDED))));
            types.add(ComponentWriter.funcTypeOf(List.of(takes), List.of(string),
                    ComponentWriter.valTypeIndex(types.size() - 1)));
            return new Ending(records, types.size() - 1);
        }

        /**
         * What the interface exports beside its functions, for them to be exportable at all: each
         * record, after the ones it names.
         */
        List<Map.Entry<String, Integer>> named() {
            return List.copyOf(records.entrySet());
        }
    }

    /**
     * A behavior a program declares and does not implement.
     *
     * @param module the module the behavior is declared in
     * @param behavior the name Souther wrote it under
     */
    public record Reach(String module, String behavior) {
    }

    /**
     * The interface a behavior the program reaches out for is asked for as: its one function,
     * taking the call's arguments and answering the envelope. The same for every such behavior.
     */
    private static final byte[] ASKED_FOR = ComponentWriter.instanceTypeOf(List.of(
            ComponentWriter.instanceDeclType(ComponentWriter.funcTypeScalars(List.of(TAKES),
                    List.of(ComponentWriter.VT_STRING), ComponentWriter.VT_STRING)),
            ComponentWriter.instanceDeclExportFunc(CALL, 0)));

    /**
     * Asks for what the program reaches out for, and hands the answers to what fills the table.
     *
     * <p>Each is asked for as an interface of its own, the same way each of a module's own
     * behaviors is offered, so a caller reads one shape whichever direction a behavior goes. What comes back is lowered
     * against the program's own memory — which is why this is written here and not beside the
     * lifts: the memory does not exist until the program has been instantiated, and the program
     * cannot be instantiated until something answers what it reaches out for.
     */
    private static void reachOut(ComponentWriter out, List<Reach> reaches, int asked, int made,
            int coreFuncs, int memory, int realloc) {
        List<byte[]> imports = new ArrayList<>();
        List<byte[]> taken = new ArrayList<>();
        List<byte[]> lowers = new ArrayList<>();
        // The instances and the functions made so far are the offered ones, one of each for each;
        // what is asked for follows them, one of each for each again.
        for (Reach reach : reaches) {
            int place = made + imports.size();
            imports.add(ComponentWriter.importInstance(
                    askedUnder(reach.module(), reach.behavior()), asked));
            taken.add(ComponentWriter.aliasInstanceFunc(place, CALL));
            lowers.add(ComponentWriter.canonLowerMemoryReallocUtf8(place, memory, realloc));
        }
        out.rawSection(ComponentWriter.SEC_IMPORT, ComponentWriter.vec(imports));
        out.rawSection(ComponentWriter.SEC_ALIAS, ComponentWriter.vec(taken));
        out.rawSection(ComponentWriter.SEC_CANON, ComponentWriter.vec(lowers));
        List<Integer> lowered = new ArrayList<>();
        for (int i = 0; i < reaches.size(); i++) {
            lowered.add(coreFuncs + i);
        }
        fillTheTable(out, memory, realloc, lowered);
    }

    /**
     * The core modules a component is built around and the two instances made first: what stands
     * where the crossing out of the program is, and the program instantiated against it. The same
     * whichever way the component's functions cross, which is the reason it is written once.
     *
     * @param reaches how many behaviors the program reaches out for
     * @param filling the module that fills the table, where the program reaches out for any
     */
    static void instantiated(ComponentWriter out, byte[] core, int reaches,
            byte @Nullable [] filling) {
        out.rawSection(ComponentWriter.SEC_CORE_MODULE, core);
        out.rawSection(ComponentWriter.SEC_CORE_MODULE, reaches == 0
                ? unreachedHost()
                : ReachingOut.answeringThroughATable(reaches));
        if (filling != null) {
            out.rawSection(ComponentWriter.SEC_CORE_MODULE, filling);
        }
        out.rawSection(ComponentWriter.SEC_CORE_INSTANCE, ComponentWriter.vec(List.of(
                ComponentWriter.coreInstanceInstantiate(1, List.of(), List.of()),
                ComponentWriter.coreInstanceInstantiate(
                        0, List.of(RuntimeAbi.IMPORT_MODULE), List.of(HOST)))));
    }

    /**
     * Instantiates the module that fills the table, handed the program's memory, the table, the
     * arena and each behavior's lowering, by its number.
     */
    static void fillTheTable(ComponentWriter out, int memory, int realloc, List<Integer> lowered) {
        List<String> names = new ArrayList<>(List.of(
                RuntimeAbi.MEMORY, ReachingOut.TABLE, RuntimeAbi.CANONICAL_REALLOC));
        List<Integer> sorts = new ArrayList<>(List.of(SORT_MEMORY, SORT_TABLE, SORT_FUNC));
        List<Integer> held = new ArrayList<>(List.of(memory, 0, realloc));
        for (int i = 0; i < lowered.size(); i++) {
            names.add(ReachingOut.lowered(i));
            sorts.add(SORT_FUNC);
            held.add(lowered.get(i));
        }
        out.rawSection(ComponentWriter.SEC_CORE_INSTANCE, ComponentWriter.vec(List.of(
                ComponentWriter.coreInstanceFromExports(names, sorts, held),
                ComponentWriter.coreInstanceInstantiate(
                        2, List.of(RuntimeAbi.IMPORT_MODULE), List.of(FIXUP_ARGS)))));
    }

    /** Which core instance holds what the program's arguments are handed to it as. */
    private static final int FIXUP_ARGS = 2;

    /** Which core instance answers what the program reaches out for. */
    static final int HOST = 0;

    private static final int SORT_FUNC = 0x00;
    private static final int SORT_TABLE = 0x01;
    private static final int SORT_MEMORY = 0x02;

    /**
     * A module standing where the crossing out of the program would be.
     *
     * <p>The runtime declares that crossing whether or not a program has anything to send across
     * it, so a component has to supply something. What a behavior sends across it is a call in
     * this module's own memory, which is not a thing the component model can carry — so a program
     * with an injected behavior is refused before it gets here, and what stands here is reached by
     * nothing.
     */
    static byte[] unreachedHost() {
        return ComponentWriter.enc(w -> {
            w.write(new byte[] {0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00});
            section(w, 1, ComponentWriter.enc(t -> t.writeUnsignedLeb128(1)
                    .write(0x60)
                    .writeUnsignedLeb128(ACROSS)
                    .write(new byte[] {0x7f, 0x7f, 0x7f})
                    .writeUnsignedLeb128(1)
                    .write(0x7e)));
            section(w, 3, ComponentWriter.enc(f -> f.writeUnsignedLeb128(1).writeUnsignedLeb128(0)));
            section(w, 7, ComponentWriter.enc(e -> {
                e.writeUnsignedLeb128(1);
                ComponentWriter.plainName(e, RuntimeAbi.IMPORT_HOST_CALL);
                e.write(0x00).writeUnsignedLeb128(0);
            }));
            section(w, 10, ComponentWriter.enc(c -> c.writeUnsignedLeb128(1)
                    .writeUnsignedLeb128(3)
                    .writeUnsignedLeb128(0)
                    .write(0x00)
                    .write(0x0b)));
        });
    }

    /** How many values the crossing out of the program takes. */
    private static final int ACROSS = 3;

    /** Which core instance the program is: the one after what stands in for the crossing. */
    static final int PROGRAM = 1;

    private static void section(WasmWriter out, int id, byte[] payload) {
        out.write(id).writeUnsignedLeb128(payload.length).write(payload);
    }

    /**
     * The interface of the one function written for {@code declared} of {@code module}. The module
     * is in the package's name and what the function is for is the interface's, so the two are
     * told apart by where the {@code /} is, and a module {@code shop.order} declaring
     * {@code admit} is not {@code shop} declaring {@code orderAdmit}. The function in it is
     * {@link #CALL} or {@link #READ}, and whatever else it holds is the boundary's own, so no name
     * a model gives a thing is a name inside it.
     *
     * <p>The one place such a name is made, for the functions that cross as JSON and for the ones
     * that cross typed alike.
     *
     * @param held the package the kind of function is under, before the module
     * @param version the version the package is at, which every interface is named with
     * @throws ProgramRefused where either name comes to none an interface writes
     */
    public static String interfaceOf(String held, String version, String module,
            String declared) {
        return packageOf(held, module) + "/" + InterfaceNames.refusedUnlessWritable(
                interfaceName(declared), module + "." + declared) + "@" + version;
    }

    /** The package the interfaces of one module's functions of one kind are in. */
    static String packageOf(String held, String module) {
        return held + "-" + writable(module);
    }

    /** The interface a behavior a module offers is called through. */
    public static String offeredAs(String module, String behavior) {
        return interfaceOf(UNDER, VERSION, module, behavior);
    }

    /**
     * The interface a behavior the program reaches out for is asked for as: not the one a module's
     * own behaviors are offered under, since these are the ones the component has none of.
     */
    public static String askedUnder(String module, String behavior) {
        return interfaceOf(ASKED, VERSION, module, behavior);
    }

    /**
     * The interface a type a caller may read a value of is read through: apart from a behavior's,
     * since a type and a behavior of one module may come to one interface name.
     */
    public static String readAs(String module, String type) {
        return interfaceOf(READ_UNDER, VERSION, module, type);
    }

    /**
     * What an interface calls a module, or why it can call it nothing.
     *
     * <p>Asked of every module of an offering when the offering is made ({@link Offering},
     * {@link TypedOffering}), so what writes one out later is answered and not refused.
     *
     * @throws ProgramRefused where the module's name comes to none an interface writes
     */
    static String writable(String module) {
        return InterfaceNames.refusedUnlessWritable(interfaceName(module.replace('.', '-')),
                "the module " + module);
    }

    /**
     * Refuses two things of one module that Souther tells apart and whose interfaces one package
     * would call alike: behaviors, or types a caller may read ({@link #interfaceName}).
     *
     * <p>Asked where an {@link Offering} is made rather than where a component is built, because
     * what a program offers is the same whether it is written as a component or only written down.
     *
     * @param held the package the kind of function is under, before the module
     * @param declared the behaviors or the types of the module, by the name Souther wrote
     * @throws ProgramRefused where one of them cannot be named, or two come to one name
     * @throws IllegalArgumentException where one of them is handed twice
     */
    static void apartIn(String held, String module, Collection<String> declared) {
        InterfaceNames names = new InterfaceNames(packageOf(held, module));
        for (String each : declared) {
            String written = module + "." + each;
            names.give(InterfaceNames.refusedUnlessWritable(interfaceName(each), written), each,
                    "the interface for " + written);
        }
    }

    /** Refuses what {@link #apartIn} does, of the behaviors a module offers. */
    static void offeredApart(String module, Collection<String> behaviors) {
        apartIn(UNDER, module, behaviors);
    }

    /** Refuses what {@link #apartIn} does, of the types of a module a caller may read. */
    static void readApart(String module, Collection<String> types) {
        apartIn(READ_UNDER, module, types);
    }

    /** Refuses what {@link #apartIn} does, of the behaviors of a module reached out for. */
    static void askedApart(String module, Collection<String> behaviors) {
        apartIn(ASKED, module, behaviors);
    }

    /**
     * What an interface calls a behavior.
     *
     * <p>Souther writes a name as words run together with each but the first capitalised, or with
     * an underscore between them; an interface writes one as words with a dash between them. A
     * digit begins no word, so it stays with the one it was written in.
     *
     * <p>Two names can come to one here — Souther admits {@code Doubled} beside {@code doubled},
     * and {@code with_vat} beside {@code withVat}, and an interface has one name for each pair. So
     * this says what a name comes to and the caller says what to do where two agree.
     */
    public static String interfaceName(String behavior) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < behavior.length(); i++) {
            char held = behavior.charAt(i);
            if (held == '_') {
                out.append('-');
            } else if (Character.isUpperCase(held)) {
                if (i > 0) {
                    out.append('-');
                }
                out.append(Character.toLowerCase(held));
            } else {
                out.append(held);
            }
        }
        return out.toString();
    }

    /** The shape a name has to have for an interface to be able to write it down. */

    /** The names the generated core functions a component lifts are exported under. */
    public static final class Lifted {

        /** What every lifted function's post-return is, because all any of them owes is the arena. */
        public static final String POST_RETURN = "souther#post-return";

        private Lifted() {
        }

        /** The name the function that lifts a behavior's core export is exported under. */
        public static String wrapping(String export) {
            return export + "#lifted";
        }

        /**
         * The name the function that reads a value of one type, lifted, is exported under.
         *
         * @param type the type, as its module and its name
         */
        public static String reading(String type) {
            return "decode:" + type + "#lifted";
        }

        /** The name the function a typed behavior is lifted from is exported under. */
        public static String typed(String export) {
            return export + "#typed";
        }

        /**
         * The name the function a value of one type is read through, typed, is exported under.
         *
         * @param type the type, as its module and its name
         */
        public static String typedReading(String type) {
            return "decode:" + type + "#typed";
        }
    }

    /** The aliases a component takes out of the core instance, in the order it takes them. */
    private static final class Aliases {

        private final List<byte[]> written = new ArrayList<>();
        private final int instance;
        private int taken;

        Aliases(int instance) {
            this.instance = instance;
        }

        int coreMemory(String name) {
            written.add(ComponentWriter.aliasCoreMemory(instance, name));
            // A memory and a function are counted apart, so the first alias of each is nothing.
            return 0;
        }

        int coreFunc(String name) {
            written.add(ComponentWriter.aliasCoreFunc(instance, name));
            return taken++;
        }

        List<byte[]> written() {
            return written;
        }

        /** How many core functions have been taken, which is where the next one is written. */
        int taken() {
            return taken;
        }
    }
}
