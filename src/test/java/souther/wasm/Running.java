package souther.wasm;

import com.dylibso.chicory.runtime.HostFunction;
import com.dylibso.chicory.runtime.ImportValues;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.WasmFunctionHandle;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.MemoryLimits;
import com.dylibso.chicory.wasm.types.ValType;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import souther.wasm.abi.FailureRecord;
import souther.wasm.abi.RuntimeAbi;
import souther.wasm.link.LinkPlan;
import souther.wasm.link.Linker;
import souther.wasm.link.RuntimeLayout;
import souther.wasm.link.WasmFragment;

/**
 * A module of this project's, instantiated and callable.
 *
 * <p>Everything the runtime and the linker claim is claimed about a file, so a test that did not
 * run the file would be checking this project against itself. This is what runs it.
 */
public final class Running {

    private final Instance instance;
    private final byte[] module;

    private Running(Instance instance, byte[] module) {
        this(instance, module, java.util.Map.of());
    }

    private Running(Instance instance, byte[] module, java.util.Map<String, Integer> slots) {
        this.instance = instance;
        this.module = module;
        this.slots = slots;
    }

    /**
     * A linked module that counts every instruction it runs, for {@link #costOf}: what a call
     * costs, the same on every run and every machine, where a clock is not.
     */
    public static Running counted(byte[] module) {
        long[] executed = new long[1];
        Running counting = new Running(Instance.builder(parsed(module))
                .withUnsafeExecutionListener((instruction, stack) -> executed[0]++)
                .build(), module);
        counting.counting = executed;
        return counting;
    }

    /** How many instructions the instance has run, where it counts them. */
    private long[] counting;

    /**
     * What one call costs: the instructions it ran and the room the arena handed it, the arena
     * handed back after.
     *
     * @param arguments the call's arguments, as one JSON array
     */
    public Cost costOf(String export, String arguments) {
        if (counting == null) {
            throw new IllegalStateException("an instance that counts nothing: Running.counted");
        }
        int mark = call(RuntimeAbi.ALLOC_MARK);
        int staged = staged(arguments);
        int before = call(RuntimeAbi.ALLOC_MARK);
        long ran = counting[0];
        callWithString(export, staged, arguments.getBytes(StandardCharsets.UTF_8).length);
        Cost cost = new Cost(counting[0] - ran,
                Integer.toUnsignedLong(call(RuntimeAbi.ALLOC_MARK)) - Integer.toUnsignedLong(before));
        call(RuntimeAbi.ALLOC_RESET, mark);
        return cost;
    }

    /** What a call cost, in instructions run and in bytes of arena handed out. */
    public record Cost(long instructions, long room) {
    }

    /** The instance itself, for what lays values out in its memory ({@link CanonicalValues}). */
    public Instance instance() {
        return instance;
    }

    /** The slot each function {@link #runtimeWithSlots} was asked to put in the table went to. */
    private final java.util.Map<String, Integer> slots;

    /**
     * The runtime with the functions named put in its table and everything it exports shown, for
     * a test that writes a descriptor by hand and has to name what orders a value of it: a
     * descriptor names what reads, writes and orders one by the slot of each, and the runtime on its
     * own has no slot to name. Linked as a program would be, with nothing of a program in it.
     *
     * @param functions what the runtime exports under those names, each put in a slot
     */
    public static Running runtimeWithSlots(String... functions) {
        LinkPlan plan = LinkPlan.reading(runtimeModule());
        WasmFragment fragment = new WasmFragment(plan);
        java.util.Map<String, Integer> slots = new java.util.HashMap<>();
        for (String function : functions) {
            slots.put(function, fragment.slot(plan.functionIndexOf(function)));
        }
        plan.layout().exports().forEach((name, export) -> {
            if (export.kind() == RuntimeLayout.ExportKind.FUNCTION && !RuntimeAbi.HOST_EXPORTS.contains(name)) {
                fragment.export(name, export.index());
            }
        });
        byte[] module = Linker.unshaken(fragment);
        return new Running(instantiate(module), module, java.util.Map.copyOf(slots));
    }

    /** The slot a function {@link #runtimeWithSlots} put in the table went to. */
    public int slotOf(String function) {
        Integer slot = slots.get(function);
        if (slot == null) {
            throw new IllegalArgumentException(function + " was not put in a slot");
        }
        return slot;
    }

    /**
     * A linked module, which places its own arena from the start thunk the link generated.
     *
     * @param module the linked output
     */
    public static Running linked(byte[] module) {
        return new Running(instantiate(module), module);
    }

    /**
     * A linked module whose crossing out of the program is answered by {@code host}: handed the
     * instance and what the program's call out carries, its number and two places, and answering
     * what the call out answers.
     */
    public static Running linkedAnswering(byte[] module, WasmFunctionHandle host) {
        HostFunction hostCall = new HostFunction(
                RuntimeAbi.IMPORT_MODULE,
                RuntimeAbi.IMPORT_HOST_CALL,
                List.of(ValType.I32, ValType.I32, ValType.I32),
                List.of(ValType.I64),
                host);
        return new Running(Instance.builder(parsed(module))
                .withImportValues(ImportValues.builder().addFunction(hostCall).build())
                .build(), module);
    }

    /** What stands behind a program's calls out, as a document in and a document out. */
    public interface Host {

        /**
         * The answer to one call out, as the text of the document a host writes.
         *
         * @param reachOut the number the call out carries, which {@code souther:surface} gives
         *     each behavior the program reaches out for as its {@code reachOut}
         * @param arguments the arguments, as the array a call is written as
         */
        String answer(int reachOut, String arguments);
    }

    /**
     * A linked module whose calls out are answered by {@code host}: its answer put in the module's
     * arena through the module's own allocator, and where it is and how long answered, as a host
     * implementing a behavior does.
     */
    public static Running answeredBy(byte[] module, Host host) {
        return linkedAnswering(module, (instance, arguments) -> {
            String written = new String(
                    instance.memory().readBytes((int) arguments[1], (int) arguments[2]),
                    StandardCharsets.UTF_8);
            byte[] answer = host.answer((int) arguments[0], written)
                    .getBytes(StandardCharsets.UTF_8);
            long into = instance.export(RuntimeAbi.ALLOC).apply(answer.length)[0];
            instance.memory().write((int) into, answer);
            return new long[] {(into & 0xffff_ffffL) | ((long) answer.length << 32)};
        });
    }

    /**
     * What a behavior's export answers for {@code arguments}, a JSON array, as text, with the arena
     * the call took handed back: the one way a test calls an export and reads what it answered.
     */
    public String answerOf(String export, String arguments) {
        int mark = call(RuntimeAbi.ALLOC_MARK);
        byte[] utf8 = arguments.getBytes(StandardCharsets.UTF_8);
        long[] answer = callWithString(export, staged(arguments), utf8.length);
        String answered = new String(read((int) answer[0], (int) answer[1]), StandardCharsets.UTF_8);
        call(RuntimeAbi.ALLOC_RESET, mark);
        return answered;
    }

    /**
     * What {@code reading} reads of the record a call that ended rather than answer left, read
     * before the arena the call took is handed back, so that what the record points into the arena
     * at is still there to read.
     *
     * @throws AssertionError where the call answered, or ended without writing a record
     */
    public <T> T endingOf(String export, String arguments,
            java.util.function.Function<FailureRecord, T> reading) {
        int snapshot = call(RuntimeAbi.FAILURE_GENERATION);
        int mark = call(RuntimeAbi.ALLOC_MARK);
        String answered;
        try {
            answered = answerOf(export, arguments);
        } catch (com.dylibso.chicory.wasm.ChicoryException ended) {
            FailureRecord record = failureRecord();
            if (!record.describesTrapAfter(snapshot)) {
                throw new AssertionError(export + " trapped without writing a record", ended);
            }
            T read = reading.apply(record);
            call(RuntimeAbi.ALLOC_RESET, mark);
            return read;
        }
        throw new AssertionError(export + " answered " + answered + " rather than ending");
    }

    /**
     * A linked module whose memory cannot grow more than {@code pages} past where it starts, so that
     * running out of it is something a test can reach.
     */
    public static Running linkedWithin(byte[] module, int pages) {
        return new Running(instantiateWithin(module, pages), module);
    }

    /** What the custom section {@code name} of this module says, as text. */
    public String customSection(String name) {
        return customSection(module, name);
    }

    /**
     * What the custom section {@code name} of {@code module} says, as text.
     *
     * @throws AssertionError where the module carries no such section
     */
    public static String customSection(byte[] module, String name) {
        return new String(customSectionBytes(module, name), StandardCharsets.UTF_8);
    }

    /**
     * What the custom section {@code name} of {@code module} says, as the bytes it is.
     *
     * @throws AssertionError where the module carries no such section
     */
    public static byte[] customSectionBytes(byte[] module, String name) {
        return section(module, name)
                .orElseThrow(() -> new AssertionError("the module carries no " + name));
    }

    /** Whether a module carries a custom section of that name. */
    public static boolean carries(byte[] module, String name) {
        return section(module, name).isPresent();
    }

    private static Optional<byte[]> section(byte[] module, String name) {
        int at = 8;
        while (at < module.length) {
            int id = module[at++] & 0xff;
            long[] size = leb(module, at);
            at = (int) size[1];
            int end = at + (int) size[0];
            if (id == 0) {
                long[] length = leb(module, at);
                int nameAt = (int) length[1];
                int from = nameAt + (int) length[0];
                if (new String(module, nameAt, (int) length[0], StandardCharsets.UTF_8).equals(name)) {
                    return Optional.of(Arrays.copyOfRange(module, from, end));
                }
            }
            at = end;
        }
        return Optional.empty();
    }

    /** An unsigned LEB128 at {@code at}: the value, and where what follows it starts. */
    private static long[] leb(byte[] bytes, int at) {
        long value = 0;
        int shift = 0;
        int next = at;
        while (true) {
            int b = bytes[next++] & 0xff;
            value |= (long) (b & 0x7f) << shift;
            if ((b & 0x80) == 0) {
                return new long[] {value, next};
            }
            shift += 7;
        }
    }

    /**
     * The runtime on its own, with the arena placed by hand.
     *
     * <p>Unlinked, so it has no start section and nothing has told it where its arena goes. What a
     * link would compute from the last segment it placed is here just the runtime's own heap base,
     * because nothing was appended.
     */
    public static Running bareRuntime() {
        byte[] module = runtimeModule();
        return placed(new Running(instantiate(module), module));
    }

    /** The runtime on its own, as {@link #bareRuntime}, with memory that cannot grow at all. */
    public static Running bareRuntimeThatCannotGrow() {
        byte[] module = runtimeModule();
        return placed(new Running(instantiateWithin(module, 0), module));
    }

    private static Running placed(Running running) {
        running.instance.export(RuntimeAbi.RUNTIME_INIT)
                .apply(RuntimeLayout.of(running.module).heapBase(running.module), 0);
        return running;
    }

    /** The runtime module this build carries. */
    public static byte[] runtimeModule() {
        try (InputStream in = RuntimeAbi.class.getResourceAsStream("/souther/wasm/runtime.wasm")) {
            if (in == null) {
                throw new IllegalStateException("this build carries no runtime module");
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Calls an export taking one number, answering its first result or zero where it has none. */
    public int call(String export, int argument) {
        long[] answer = instance.export(export).apply(argument);
        return answer == null || answer.length == 0 ? 0 : (int) answer[0];
    }

    /** Calls an export taking nothing and answering one number. */
    public int call(String export) {
        return (int) instance.export(export).apply()[0];
    }

    /** Calls an export taking a pointer and a length and answering a pointer and a length. */
    public long[] callWithString(String export, int pointer, int length) {
        return instance.export(export).apply(pointer, length);
    }

    /** Calls an export taking two numbers and answering one. */
    public int call(String export, int first, int second) {
        return (int) instance.export(export).apply(first, second)[0];
    }

    /** Calls an export answering nothing. */
    public void run(String export) {
        instance.export(export).apply();
    }

    /** Calls an export taking three numbers and answering nothing. */
    public void run(String export, int first, int second, int third) {
        instance.export(export).apply(first, second, third);
    }

    /** Calls an export taking four numbers and answering one. */
    public int call(String export, int first, int second, int third, int fourth) {
        return (int) instance.export(export).apply(first, second, third, fourth)[0];
    }

    /** Calls an export taking any numbers and answering nothing. */
    public void runWith(String export, long... arguments) {
        instance.export(export).apply(arguments);
    }

    /** Calls an export taking any numbers and answering what it answers. */
    public long[] callWith(String export, long... arguments) {
        return instance.export(export).apply(arguments);
    }

    /** Calls an export answering a pointer and a length packed into one number. */
    public long callPacked(String export, long... arguments) {
        return instance.export(export).apply(arguments)[0];
    }

    /** Stages text in the arena and answers where it went. */
    public int staged(String text) {
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        int address = call(RuntimeAbi.ALLOC, utf8.length);
        write(address, utf8);
        return address;
    }

    /** The text a packed answer points at. */
    public String textOf(long packed) {
        return new String(
                read(RuntimeAbi.pointerOf(packed), RuntimeAbi.lengthOf(packed)),
                StandardCharsets.UTF_8);
    }

    /** Writes bytes into the module's memory. */
    public void write(int address, byte[] bytes) {
        instance.memory().write(address, bytes);
    }

    /** How many bytes of memory the instance has now. */
    public int memoryBytes() {
        return instance.memory().pages() * 65536;
    }

    /** Reads bytes out of the module's memory. */
    public byte[] read(int address, int length) {
        return instance.memory().readBytes(address, length);
    }

    /** What the runtime wrote about the call it ended, wherever it put the record. */
    public FailureRecord failureRecord() {
        int address = call(RuntimeAbi.FAILURE_ADDR);
        ByteBuffer record = ByteBuffer
                .wrap(read(address, RuntimeAbi.FAILURE_BYTES))
                .order(ByteOrder.LITTLE_ENDIAN);
        return FailureRecord.read(record, 0);
    }

    private static Instance instantiate(byte[] module) {
        return builderFor(module).build();
    }

    /** An instance whose memory grows at most {@code pages} past what the module starts with. */
    private static Instance instantiateWithin(byte[] module, int pages) {
        int starts = parsed(module).memorySection().orElseThrow().getMemory(0).limits().initialPages();
        return builderFor(module).withMemoryLimits(new MemoryLimits(starts, starts + pages)).build();
    }

    private static Instance.Builder builderFor(byte[] module) {
        HostFunction hostCall = new HostFunction(
                RuntimeAbi.IMPORT_MODULE,
                RuntimeAbi.IMPORT_HOST_CALL,
                List.of(ValType.I32, ValType.I32, ValType.I32),
                List.of(ValType.I64),
                (instance, arguments) -> new long[] {0});
        return Instance.builder(parsed(module))
                .withImportValues(ImportValues.builder().addFunction(hostCall).build());
    }

    /**
     * {@code module}, parsed once for every instance made of the same bytes.
     *
     * <p>Reading a module is most of what making an instance of one costs, and it is a question of
     * the bytes alone: what an instance holds of its own — its memory, its globals, its table — is
     * made when it is built, so every test still runs on an instance nothing else has touched.
     * Only the last few are kept, which is where the same bytes come back: the next test of a class
     * running the program the last one did.
     */
    private static WasmModule parsed(byte[] module) {
        return PARSED.of(ByteBuffer.wrap(module),
                asked -> ByteBuffer.wrap(module.clone()), asked -> Parser.parse(module));
    }

    private static final Recent<ByteBuffer, WasmModule> PARSED = new Recent<>(8);
}
