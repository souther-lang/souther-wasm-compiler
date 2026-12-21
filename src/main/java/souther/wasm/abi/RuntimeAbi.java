package souther.wasm.abi;

/**
 * What a linked Souther module answers with, and what it asks of whoever runs it.
 *
 * <p>The other side of {@code runtime/src/lib.rs}. Every name here is exported or imported by that
 * crate, and the two are checked against each other by a test that reads the compiled module
 * rather than by anyone remembering to keep them in step.
 *
 * <h2>Calling an export</h2>
 *
 * <p>A behavior takes JSON and answers JSON, as UTF-8 bytes in this module's memory addressed by
 * a pointer and a length. Reclaiming them is the caller's, on rontolisp's recipe:
 *
 * <ol>
 *   <li>read {@link #FAILURE_GENERATION} and keep it,
 *   <li>call {@link #ALLOC_MARK},
 *   <li>call {@link #ALLOC} for the input and write it,
 *   <li>call the export,
 *   <li>copy the answer's bytes out of memory,
 *   <li>call {@link #ALLOC_RESET} with the mark.
 * </ol>
 *
 * <p>The answer is a live pointer into the arena, so the reset has to come after the read. An
 * instance serves one call at a time: the arena is one bump region with one top, so a second call
 * entered before the first has reset would allocate over what the first is about to return. A call
 * made from inside {@link #IMPORT_HOST_CALL}, by what the host supplies, is not that second call:
 * it takes its mark above everything the waiting call has allocated and resets to it before the
 * host answers, so the two nest.
 *
 * <h2>When a call traps</h2>
 *
 * <p>A trap leaves the instance usable — the caller still resets with the mark it took. Which
 * trap it was is read from the failure record: call {@link #FAILURE_GENERATION} again, and only
 * when it differs from the snapshot does the record describe the trap. An unchanged generation
 * means the wasm faulted on its own account, and the record still holds an older failure.
 *
 * <p>Where calls nest, the snapshot is not enough: a call the host made from inside
 * {@link #IMPORT_HOST_CALL} that ended moved the generation on, and the waiting call, trapping
 * afterwards for another reason or because the host threw, would read that record as its own. The
 * innermost call that ended is always the first to read the record, so a host keeps the last
 * generation it has told a caller of and reads the record only where the generation differs from
 * that one. Without nesting, that is the snapshot.
 */
public final class RuntimeAbi {

    private RuntimeAbi() {
    }

    /**
     * The version {@link #ABI_VERSION} answers for a runtime this compiler emits against.
     *
     * <p>Raised to 4 when the reason vocabulary stopped naming Souther's own abort semantics a
     * second time and started only representing {@code souther.compiler.abort.AbortKind} (issue
     * #23): see {@code runtime/src/lib.rs}'s own note on its {@code ABI_VERSION} for what changed.
     * Raised to 5 when what {@link Kernels#STRING_MATCHES} is told became the image of the
     * pattern's machine that notation-199x writes, in place of this compiler's own list of steps.
     * Raised to 6 when the layout of a cell became something a generated body relies on
     * ({@link Cell}), and a walk began to grow a map in place. Raised to 7 when a call could end
     * for a reason it could not before, {@code NO_SUCH_TYPE}: a host naming reasons by the numbers
     * of 6 would not know it. Raised to 8 when an issue became Raoh's, with a message key and the
     * metadata its constraint carries, and a descriptor of a type with rules came to point at what
     * each rule is reported as: a host reading the issues of 7 would find neither. Raised to 9 when
     * {@code ++} stopped having entries of its own (issue #26): on strings it is
     * {@link Kernels#STRING_APPEND} and on lists {@link #LIST_APPEND}. Raised to 10 when a list
     * came to point at its elements rather than hold them, read through {@link #LIST_ELEMENTS},
     * and a set and a map changed one member at a time came to be held as a tree. Raised to 11
     * when a {@code Rational} came to be a value, read through {@link Kernels#RATIONAL_ADD} and the
     * rest of its functions, and {@code /} came to answer one: the {@code /} of a truncated
     * {@code Int} and of a rounded {@code Decimal} are gone. Raised to 12 when a call the runtime
     * ends came to be left through {@link #END_CALL}, which a component's link makes a throw, and
     * a component's lifted result came to be a {@code result<string, ended>}: {@link #LIFT_AREA}
     * writes the case before the string, and {@link #LIFT_ENDED} writes the other case. Raised to
     * 13 when what reads, writes and orders a value of a type came to be named by the type's
     * descriptor ({@link Operations}) rather than chosen by the runtime from its kind (issue #44),
     * a constraint came to name what evaluates it ({@link Constraints}), and
     * {@link #RUNTIME_INIT} came to be handed the program's descriptors of the primitives. Raised
     * to 14 when {@link #IMPORT_HOST_CALL} stopped being handed a buffer and came to answer where
     * the answer is and how long (issue #62): a buffer too short for the answer meant a second
     * call, which ran what the host supplied a second time. Raised to 15 when a call could end for a
     * reason it could not before, {@link WasmFault#INVALID_HOST_ANSWER} (issue #63), whose record
     * points at the behavior's name and at the issues, raised by {@link #READ_ANSWER}, which an
     * injected behavior's answer came to be read through, and {@link #LIFT_ENDED} came to write the
     * two as the {@code invalid-answer} of a component's {@code ended}, beside the reason. Raised to
     * 16 when the last of the sixteen bytes before a descriptor came to say where a value of its
     * type lies when it crosses typed, and a typed component's lifted functions came to answer
     * through {@link #TYPED_ANSWERED}, {@link #TYPED_REFUSED} and {@link #TYPED_ENDED} (issue #73).
     * Raised to 17 when a set of alternatives came to end in the address of an index of its cases,
     * so that which case a value is is read off the value once and not asked of each case in turn,
     * and {@link #CLASSIFY} came to answer the same of a table a body carries, and the bytes before a
     * descriptor came to be twenty-four, two more saying where the index of its names and the index
     * of its cases are, so that a key's field, a tag's case and a value's case are found by one
     * lookup, each only for a type the program asks that of (issue #77). At 18 a component's
     * {@code ended}, the JSON one and the typed one, carries the whole failure record — the reason,
     * the descriptor, both words, and the words the model wrote where it wrote some — where it
     * carried the reason and an invalid answer, so a component's host is told what a core module's
     * host reads.
     */
    public static final int VERSION = 18;

    /**
     * What reads, writes and orders a value of each kind, which a descriptor names by the slot of
     * each in the bytes before it: its reader at {@code -16}, its writer at {@code -12}
     * and its order at {@code -8}.
     *
     * <p>Named by the descriptor and not chosen by the runtime from the descriptor's kind, so that
     * a module carries what reads, writes and orders the kinds its program asks that of, and no
     * others: chosen by the kind, all of them are reached from any one, and a module reading an
     * {@code Int} carries what normalizes text and what does exact arithmetic.
     *
     * <p>A reader is {@code (i32 document, i32 descriptor, i32 path, i32 length) -> i32}, as
     * {@link #READ}; a writer is {@code (i32 cell, i32 descriptor)}, writing into the run
     * {@link #WRITE} is writing; an order is {@code (i32 left, i32 right, i32 descriptor) -> i32},
     * where the two stand among a set's members.
     */
    public static final class Operations {

        private Operations() {
        }

        public static final String READ_INT = "__souther_read_int";
        public static final String READ_BOOL = "__souther_read_bool";
        public static final String READ_STRING = "__souther_read_string";
        public static final String READ_DECIMAL = "__souther_read_decimal";
        /** A {@code Date}, a {@code Time}, a {@code DateTime} or an {@code Instant}. */
        public static final String READ_TEMPORAL = "__souther_read_temporal";
        public static final String READ_UNIT = "__souther_read_unit";
        public static final String READ_PRODUCT = "__souther_read_product";
        public static final String READ_NEWTYPE = "__souther_read_newtype";
        public static final String READ_SUM = "__souther_read_sum";
        public static final String READ_ENUMERATION = "__souther_read_enumeration";
        public static final String READ_LIST = "__souther_read_list";
        public static final String READ_SET = "__souther_read_set";
        public static final String READ_MAP = "__souther_read_map";
        public static final String READ_OPTION = "__souther_read_option";

        public static final String WRITE_INT = "__souther_write_int";
        public static final String WRITE_BOOL = "__souther_write_bool";
        public static final String WRITE_STRING = "__souther_write_string";
        public static final String WRITE_DECIMAL = "__souther_write_decimal";
        /** A {@code Date}, a {@code Time}, a {@code DateTime} or an {@code Instant}. */
        public static final String WRITE_TEMPORAL = "__souther_write_temporal";
        public static final String WRITE_UNIT = "__souther_write_unit";
        public static final String WRITE_PRODUCT = "__souther_write_product";
        public static final String WRITE_NEWTYPE = "__souther_write_newtype";
        public static final String WRITE_SUM = "__souther_write_sum";
        public static final String WRITE_ENUMERATION = "__souther_write_enumeration";
        public static final String WRITE_LIST = "__souther_write_list";
        public static final String WRITE_SET = "__souther_write_set";
        public static final String WRITE_MAP = "__souther_write_map";
        public static final String WRITE_OPTION = "__souther_write_option";

        public static final String ORDER_INT = "__souther_order_int";
        public static final String ORDER_BOOL = "__souther_order_bool";
        public static final String ORDER_STRING = "__souther_order_string";
        public static final String ORDER_DECIMAL = "__souther_order_decimal";
        public static final String ORDER_RATIONAL = "__souther_order_rational";
        /** A {@code Date}, a {@code Time} or a {@code DateTime}. */
        public static final String ORDER_TEMPORAL = "__souther_order_temporal";
        public static final String ORDER_INSTANT = "__souther_order_instant";
        /** A unit, a shape, or a set of alternatives of them, each read as what it was made as. */
        public static final String ORDER_DECLARED = "__souther_order_declared";
        public static final String ORDER_NEWTYPE = "__souther_order_newtype";
        public static final String ORDER_TUPLE = "__souther_order_tuple";
        /** A list or a set. */
        public static final String ORDER_LIST = "__souther_order_list";
        public static final String ORDER_MAP = "__souther_order_map";
        public static final String ORDER_OPTION = "__souther_order_option";
    }

    /**
     * What evaluates a constraint, one for each family of rules, which a constraint names by the
     * slot of it in its first word.
     *
     * <p>{@code (i32 value, i32 descriptor, i32 constraint, i32 path, i32 length) -> i32}: whether
     * the value breaks the constraint, having reported it where it does.
     */
    public static final class Constraints {

        private Constraints() {
        }

        /** A {@code String}'s length. */
        public static final String LENGTH = "__souther_constraint_length";
        /** A {@code String} matching a pattern. */
        public static final String PATTERN = "__souther_constraint_pattern";
        /** An {@code Int}'s bounds. */
        public static final String BOUND = "__souther_constraint_bound";
        /** A {@code Decimal}'s bounds. */
        public static final String AMOUNT = "__souther_constraint_amount";
        /** A list's length. */
        public static final String SIZE = "__souther_constraint_size";
        /** A list holding no value twice. */
        public static final String UNIQUE = "__souther_constraint_unique";
        /** A map's size. */
        public static final String ENTRIES = "__souther_constraint_entries";
    }

    /**
     * What of the runtime a linked module still shows its host: the memory, and what the steps
     * above and the canonical ABI call.
     *
     * <p>Everything else the runtime exports is there for the link to call, and a linked module
     * keeps only what its own bodies reach of it. A runtime export left showing would be a root the
     * link could not leave out, and every kernel would be carried by every program.
     */
    public static final java.util.List<String> HOST_EXPORTS = java.util.List.of(
            RuntimeAbi.MEMORY, RuntimeAbi.ALLOC, RuntimeAbi.ALLOC_MARK, RuntimeAbi.ALLOC_RESET,
            RuntimeAbi.FAILURE_ADDR, RuntimeAbi.FAILURE_GENERATION, RuntimeAbi.ABI_VERSION,
            RuntimeAbi.CANONICAL_REALLOC);

    /** The module a linked output imports from. */
    public static final String IMPORT_MODULE = "souther";

    /** Reaches an injected behavior. See {@link #HOST_CALL} for what the two sides own. */
    public static final String IMPORT_HOST_CALL = "host_call";

    /** The linear memory a caller stages arguments in and reads answers out of. */
    public static final String MEMORY = "memory";

    /** What the canonical ABI allocates and reallocates with. */
    public static final String CANONICAL_REALLOC = "cabi_realloc";

    /** Pops the arena back to where it began, which is what a post-return gives back. */
    public static final String ARENA_REWIND = "__souther_arena_rewind";

    /**
     * {@code (i32 at, i32 length) -> i32}: puts a string a call answered with where a component
     * reads a result from, as its {@code ok}. Writes a static area and hands nothing out.
     */
    public static final String LIFT_AREA = "__souther_lift_area";

    /**
     * {@code () -> i32}: puts why the failure record says the call ended where a component reads a
     * result from, as its {@code err}: the reason, and for
     * {@link WasmFault#INVALID_HOST_ANSWER} the behavior's name and the issues the record points
     * at. Writes the same static area, so it cannot itself run out of memory.
     */
    public static final String LIFT_ENDED = "__souther_lift_ended";

    /**
     * {@code (i32 count) -> i32}: room for that many core values a typed function was handed, one
     * to an eight-byte slot, each nothing until it is put there.
     */
    public static final String TYPED_SLOTS = "__souther_typed_slots";

    /**
     * {@code (i32 at, i32 arguments) -> i32}: the arguments a typed function was handed, in the
     * slots or the record at {@code at}, as the array of them a JSON call's arguments are read
     * from. {@code arguments} is where the function's arguments record is ({@code runtime/src/typed.rs}).
     */
    public static final String TYPED_ARGUMENTS = "__souther_typed_arguments";

    /**
     * {@code (i32 values, i32 arguments, i32 at)}: writes the values at {@code values}, one cell to
     * a word, as the arguments of a call to a typed function, flattened into the slots at
     * {@code at} or laid out as the record of them there.
     */
    public static final String TYPED_LOWERED = "__souther_typed_lowered";

    /**
     * {@code (i32 cell, i32 descriptor, i32 result) -> i32}: writes what a typed function answers,
     * the {@code ok} of its result, and answers where. {@code result} is where the function's
     * result record is.
     */
    public static final String TYPED_ANSWERED = "__souther_typed_answered";

    /**
     * {@code (i32 result) -> i32}: writes the {@code err} of a typed function's result that the
     * boundary refused, the issues found as records, and answers where.
     */
    public static final String TYPED_REFUSED = "__souther_typed_refused";

    /**
     * {@code (i32 result) -> i32}: writes the {@code err} of a typed function's result that the
     * runtime ended, as {@link #LIFT_ENDED} writes a JSON one's, into a static area.
     */
    public static final String TYPED_ENDED = "__souther_typed_ended";

    /**
     * {@code (i32 at, i32 answer, i64 behavior) -> i32}: reads what a typed function the program
     * reaches out to answered, at {@code at}, as {@link #READ_ANSWER} reads a JSON one.
     * {@code answer} is where the behavior's answer record is.
     */
    public static final String TYPED_ANSWER = "__souther_typed_answer";

    /**
     * {@code () -> !}: leaves a call whose reason the failure record holds, carrying nothing. A
     * core module traps here; a component's link replaces the body with a throw its lifted
     * functions catch.
     */
    public static final String END_CALL = "__souther_end_call";

    /** {@code (i32 size) -> i32}: zeroed bytes from the arena. */
    public static final String ALLOC = "__ronto_alloc";

    /** {@code () -> i32}: the arena's top, to pop back to. */
    public static final String ALLOC_MARK = "__ronto_alloc_mark";

    /** {@code (i32 mark) -> ()}: pops the arena back to a mark it issued. */
    public static final String ALLOC_RESET = "__ronto_alloc_reset";

    /**
     * {@code (i32 static_end, i32 primitives) -> ()}: places the arena, and takes where the
     * program's descriptors of the primitives are, nothing where it holds none. Called by the
     * generated start thunk.
     */
    public static final String RUNTIME_INIT = "__souther_runtime_init";

    /** {@code () -> i32}: the failure record's address. */
    public static final String FAILURE_ADDR = "__souther_failure_addr";

    /** {@code () -> i32}: the generation the failure record carries. */
    public static final String FAILURE_GENERATION = "__souther_failure_generation";

    /** {@code () -> i32}: the ABI this runtime answers as, against {@link #VERSION}. */
    public static final String ABI_VERSION = "__souther_abi_version";

    /**
     * {@code (i32 reason, i32 descriptor, i64 aux0, i64 aux1) -> !}: writes the failure record and
     * leaves the call through {@link #END_CALL}. Every abort a generated body raises goes through
     * this one.
     */
    public static final String ABORT = "__souther_abort";

    /**
     * {@code (i32 behavior_id, i32 in_ptr, i32 in_len) -> i64}: reaches an injected behavior and
     * answers the arena pointer and length of what came back, packed low and high.
     *
     * <p>{@link #IMPORT_HOST_CALL} has the same shape. A host runs the behavior once, puts the
     * encoded answer in the arena through {@link #ALLOC} and answers where it is: the length is
     * known before anything is allocated, so there is no buffer that can turn out too short and no
     * second call. The answer lives in the arena of the call that reached out, and goes when that
     * call's caller resets to its mark.
     */
    public static final String HOST_CALL = "__souther_host_call";

    /**
     * The table a closure's slot and a descriptor's invariant slot live in.
     *
     * <p>The runtime declares it and calls through it, so a generated body reaches another through
     * a slot rather than through whatever table a recompilation of the runtime happened to make.
     * The link appends element segments to this one and raises its minimum to fit them.
     */
    public static final String TABLE = "__indirect_function_table";

    /** {@code (i32 slot, i32 argument) -> i32}: reaches the function in a slot of {@link #TABLE}. */
    public static final String CALL_SLOT = "__souther_call_slot";

    /** {@code i32}: where the linker's own data may begin, read out of the global section. */
    public static final String HEAP_BASE = "__heap_base";

    /** {@code i32}: where the runtime's own data ends. */
    public static final String DATA_END = "__data_end";

    /** {@code (i32 ptr, i32 len) -> i32}: parses a document into the cell it is. */
    public static final String JSON_PARSE = "__souther_json_parse";

    /** {@code (i32 cell) -> i32}: what kind of value a cell is, from {@link JsonTag}. */
    public static final String JSON_TAG = "__souther_json_tag";

    /** {@code (i32 cell) -> i32}: bytes for a string or a number, entries for a container. */
    public static final String JSON_LENGTH = "__souther_json_length";

    /** {@code (i32 cell) -> i32}: where a string's or a number's bytes start. */
    public static final String JSON_BYTES = "__souther_json_bytes";

    /** {@code (i32 cell, i32 index) -> i32}: an array's element. */
    public static final String JSON_ELEMENT = "__souther_json_element";

    /** {@code (i32 cell, i32 index) -> i32}: an object entry's key, which is a string cell. */
    public static final String JSON_KEY = "__souther_json_key";

    /** {@code (i32 cell, i32 index) -> i32}: an object entry's value. */
    public static final String JSON_VALUE = "__souther_json_value";

    /** {@code (i64 value) -> i64}: a whole number as text, answered packed. */
    public static final String JSON_WRITE_INT = "__souther_json_write_int";

    /** {@code (i32 value) -> i64}: a boolean as text, answered packed. */
    public static final String JSON_WRITE_BOOL = "__souther_json_write_bool";

    /** {@code (i32 ptr, i32 len) -> i64}: a string quoted and escaped, answered packed. */
    public static final String JSON_WRITE_STRING = "__souther_json_write_string";

    /** {@code (i32 document, i32 expected) -> ()}: checks that a call was handed its arguments. */
    public static final String CHECK_ARGUMENTS = "__souther_check_arguments";

    /** {@code (i32 document, i32 index) -> i32}: one argument of a call. */
    public static final String ARGUMENT = "__souther_argument";

    /**
     * {@code (i32 json, i32 descriptor, i32 path, i32 pathLength) -> i32}: a JSON value read as a
     * value of the type a descriptor describes, or nothing where it could not be.
     */
    public static final String READ = "__souther_read";

    /**
     * {@code (i32 at, i32 length, i32 descriptor, i64 behavior) -> i32}: what a host answered for
     * an injected behavior, read as the value of the type the descriptor describes, or the call
     * ended as {@link WasmFault#INVALID_HOST_ANSWER}. {@code behavior} is where the behavior's name
     * is in static memory and how long, packed, which the record's {@code aux0} then holds.
     */
    public static final String READ_ANSWER = "__souther_read_answer";

    /** {@code (i32 descriptor) -> i32}: a cell of a declared shape, its fields not yet filled. */
    public static final String RECORD = "__souther_record";

    /** {@code (i32 cell, i32 index, i32 value) -> ()}: puts a value in one of a record's fields. */
    public static final String RECORD_SET = "__souther_record_set";

    /** {@code (i32 cell, i32 index) -> i32}: the value in one of a record's fields. */
    public static final String RECORD_GET = "__souther_record_get";

    /** {@code (i32 descriptor) -> i32}: the one value of a type that has one. */
    public static final String UNIT = "__souther_unit";

    /** {@code (i32 held) -> i32}: starts the array a crossing's arguments are written as. */
    public static final String WRITE_ARGUMENTS = "__souther_arguments";

    /** {@code (i32 document, i32 value, i32 descriptor) -> ()}: writes one more argument. */
    public static final String WRITE_ARGUMENT = "__souther_argument_written";

    /** {@code (i32 document) -> i32}: closes the array. */
    public static final String SEAL_ARGUMENTS = "__souther_arguments_sealed";

    /** {@code (i32 document) -> i32}: where a written array of arguments starts. */
    public static final String ARGUMENTS_BYTES = "__souther_arguments_bytes";

    /** {@code (i32 document) -> i32}: how long a written array of arguments is. */
    public static final String ARGUMENTS_LENGTH = "__souther_arguments_length";

    /** {@code (i32 held) -> i32}: values written together, with nothing in them yet. */
    public static final String TUPLE = "__souther_tuple";

    /** {@code (i32 cell, i32 index, i32 value) -> ()}: puts a value at a place of a tuple. */
    public static final String TUPLE_SET = "__souther_tuple_set";

    /** {@code (i32 cell, i32 index) -> i32}: what a tuple holds at a place. */
    public static final String TUPLE_GET = "__souther_tuple_get";

    /** {@code (i32 slot, i32 captured) -> i32}: a block as a value. */
    public static final String CLOSURE = "__souther_closure";

    /** {@code (i32 cell) -> i32}: the table slot a closure's body sits in. */
    public static final String CLOSURE_SLOT = "__souther_closure_slot";

    /** {@code (i32 cell) -> i32}: what a closure was written among. */
    public static final String CLOSURE_CAPTURED = "__souther_closure_captured";

    /** {@code (i32 count) -> i32}: room for that many cells a closure reads from around it. */
    public static final String CAPTURES = "__souther_captures";

    /** {@code (i32 captures, i32 index, i32 value) -> ()}: puts a cell at a position. */
    public static final String CAPTURE_SET = "__souther_capture_set";

    /** {@code (i32 captures, i32 index) -> i32}: the cell at a position. */
    public static final String CAPTURE_GET = "__souther_capture_get";

    /** {@code (i32 descriptor) -> i32}: a list that grows. */
    public static final String BUILDER = "__souther_builder";

    /** {@code (i32 builder, i32 value) -> i32}: the builder holding one more. */
    public static final String GROW = "__souther_grow";

    /** {@code (i32 builder, i32 value) -> i32}: the builder holding one more value. */
    public static final String GROW_ONE = "__souther_grow_one";

    /** {@code (i32 descriptor) -> i32}: a map for a walk to grow, holding nothing yet. */
    public static final String MAP_BUILDER = "__souther_map_builder";

    /**
     * {@code (i32 key, i32 value, i32 builder) -> i32}: the map a walk is growing, holding one more
     * entry, put in the map rather than in a copy of it.
     */
    public static final String MAP_PUT = "__souther_map_put";

    /** {@code (i32 builder) -> i32}: the map a walk grew, its entries in the order of their keys. */
    public static final String MAP_SEALED = "__souther_map_sealed";

    /** {@code (i32 builder) -> i32}: the list a builder has grown. */
    public static final String SEALED = "__souther_sealed";

    /** {@code (i32 descriptor, i32 length) -> i32}: a list of that many, its places empty. */
    public static final String LIST = "__souther_list";

    /** {@code (i32 cell, i32 index, i32 value) -> ()}: puts a value at a position of a list. */
    public static final String LIST_SET = "__souther_list_set";

    /** {@code (i32 cell) -> i32}: how many elements a list holds. */
    public static final String LIST_LENGTH = "__souther_list_length";

    /** {@code (i32 cell, i32 index) -> i32}: the value at a position of a list. */
    public static final String LIST_GET = "__souther_list_get";

    /** {@code (i32 value) -> i32}: an option holding that. */
    public static final String SOME = "__souther_some";

    /** {@code () -> i32}: an option holding nothing. */
    public static final String NONE = "__souther_none";

    /** {@code (i32 descriptor, i32 entries) -> i32}: a map of that many entries, its places empty. */
    public static final String MAP = "__souther_map";

    /** {@code (i32 left, i32 right) -> i32}: the {@code +} operator on {@code Int}. */
    public static final String ADD = "__souther_add";

    /** {@code (i32 left, i32 right) -> i32}: the {@code -} operator on {@code Int}. */
    public static final String SUBTRACT = "__souther_subtract";

    /** {@code (i64 a, i64 b) -> i64}: the {@code +} operator on two whole numbers held as such. */
    public static final String INT_SUM = "__souther_int_sum";

    /** {@code (i64 a, i64 b) -> i64}: the {@code -} operator on two whole numbers held as such. */
    public static final String INT_DIFFERENCE = "__souther_int_difference";

    /** {@code (i64 a, i64 b) -> i64}: the {@code *} operator on two whole numbers held as such. */
    public static final String INT_PRODUCT = "__souther_int_product";

    /** {@code (i32 cell) -> i64}: the whole number a cell holds. */
    public static final String INT_VALUE = "__souther_int_value";

    /** {@code (i32 cell) -> i32}: how many elements a list holds, as a plain number. */
    public static final String LIST_LENGTH_OF = "__souther_list_length";

    /** {@code (i32 list) -> i32}: where a list's elements are, a word each and in order. */
    public static final String LIST_ELEMENTS = "__souther_list_elements";

    /** {@code (i32 cell) -> i32}: the unary {@code -} on {@code Int}. */
    public static final String NEGATE = "__souther_negate";

    /** {@code (i32 left, i32 right) -> i32}: the {@code *} operator on {@code Int}. */
    public static final String MULTIPLY = "__souther_multiply";

    /**
     * {@code (i32 left, i32 right, i32 descriptor) -> i32}: where one value is written relative to
     * another of its type, which is what every comparison is answered by.
     */
    public static final String COMPARE = "__souther_compare";

    /**
     * {@code (i32 left, i32 right) -> i32}: where two exact quotients stand. Called by nothing a
     * body writes: a descriptor of a {@code Rational} holds the slot of it, which is how
     * {@link #COMPARE} reaches it without carrying exact arithmetic into a module that has none.
     */
    public static final String RATIONAL_ORDER = "__souther_rational_order";

    /**
     * {@code (i32 list) -> i32}: {@code List.sum} over exact quotients. An entry of its own, so
     * that {@link Kernels#LIST_SUM}, which every total reaches, carries no exact arithmetic.
     */
    public static final String RATIONAL_SUM = "__souther_rational_sum";

    /** {@code (i32 list) -> i32}: {@code List.product} over exact quotients, as {@link #RATIONAL_SUM}. */
    public static final String RATIONAL_PRODUCT = "__souther_rational_product";

    /** {@code (i32 cell) -> i32}: the {@code Bool} a cell holds, as one or zero. */
    public static final String BOOL_VALUE = "__souther_bool_value";

    /**
     * {@code (i32 cell, i32 descriptor) -> i32}: which of a type's invariants a value breaks, or
     * minus one where it breaks none.
     */
    public static final String CHECK_INVARIANTS = "__souther_check_invariants";

    /**
     * {@code (i32 cell, i32 descriptor) -> i32}: whether a value was made as that type. No generated
     * body asks it: it is the account {@link #CLASSIFY} is held to.
     */
    public static final String IS = "__souther_is";

    /** {@code (i32 cell, i32 descriptor) -> i32}: a value's place among a set's alternatives. */
    public static final String CASE_OF = "__souther_case_of";

    /**
     * {@code (i32 cell, i32 table) -> i32}: what a table of leaves ({@code CaseIndex}) maps the
     * descriptor a value was made as to, or minus one where it maps none, or the value is none of
     * a set's alternatives.
     */
    public static final String CLASSIFY = "__souther_classify";

    /** {@code (i32 cell) -> i32}: whether an option holds something. */
    public static final String IS_SOME = "__souther_is_some";

    /** {@code (i32 cell) -> i32}: what an option holds, asked where it holds something. */
    public static final String HELD = "__souther_held";

    /**
     * What the standard library declares as intrinsic, by the kernel it is.
     *
     * <p>Each takes its arguments in the order the library's own signature writes them, so nothing
     * is rearranged between a call site and the operation. Where one builds a list, it is handed
     * the descriptor of the list's type after those, because the list it makes is of a type only
     * the declaration knows.
     */
    public static final class Kernels {

        private Kernels() {
        }

        /** {@code (i32 s) -> i32}. */
        public static final String STRING_LENGTH = "__souther_string_size";
        /** {@code (i32 from, i32 to, i32 s) -> i32}. */
        public static final String STRING_SLICE = "__souther_string_slice";
        /** {@code (i32 a, i32 b) -> i32}. */
        public static final String STRING_APPEND = "__souther_string_append";
        /** {@code (i32 s) -> i32}. */
        public static final String STRING_REVERSE = "__souther_string_reverse";
        /** {@code (i32 n, i32 s) -> i32}. */
        public static final String STRING_REPEAT = "__souther_string_repeat";
        /** {@code (i32 sub, i32 s) -> i32}. */
        public static final String STRING_CONTAINS = "__souther_string_contains";

        /** {@code String.matches(pattern, s)}, told where the image of the pattern's machine is: a
         *  {@code u32} length and the image's ASCII bytes after it. */
        public static final String STRING_MATCHES = "__souther_string_matches";

        /** {@code String.fromDecimal(d)}. */
        public static final String STRING_FROM_DECIMAL = "__souther_string_from_decimal";

        /** {@code String.toDecimal(s)}. */
        public static final String STRING_TO_DECIMAL = "__souther_string_to_decimal";

        /** {@code Option.map(f, opt)}. */
        public static final String OPTION_MAP = "__souther_option_map";
        /** {@code (i32 prefix, i32 s) -> i32}. */
        public static final String STRING_STARTS_WITH = "__souther_string_starts_with";
        /** {@code (i32 suffix, i32 s) -> i32}. */
        public static final String STRING_ENDS_WITH = "__souther_string_ends_with";
        /** {@code (i32 s) -> i32}. */
        public static final String STRING_TRIM = "__souther_string_trim";
        /** {@code (i32 n) -> i32}. */
        public static final String STRING_FROM_INT = "__souther_string_from_int";
        /** {@code (i32 sep, i32 s, i32 descriptor) -> i32}. */
        public static final String STRING_SPLIT = "__souther_string_split";
        /** {@code (i32 sep, i32 xs) -> i32}. */
        public static final String STRING_JOIN = "__souther_string_join";
        /** {@code (i32 xs) -> i32}. */
        public static final String STRING_CONCAT = "__souther_string_concat_all";
        /** {@code (i32 target, i32 replacement, i32 s) -> i32}. */
        public static final String STRING_REPLACE = "__souther_string_replace";
        /** {@code (i32 s) -> i32}. */
        public static final String STRING_LOWERCASE = "__souther_string_lowercase";
        /** {@code (i32 s) -> i32}. */
        public static final String STRING_UPPERCASE = "__souther_string_uppercase";
        /** {@code (i32 s, i32 descriptor) -> i32}. */
        public static final String STRING_WORDS = "__souther_string_words";
        /** {@code (i32 s, i32 descriptor) -> i32}. */
        public static final String STRING_LINES = "__souther_string_lines";
        /** {@code (i32 width, i32 pad, i32 s) -> i32}. */
        public static final String STRING_PAD_LEFT = "__souther_string_pad_left";
        /** {@code (i32 width, i32 pad, i32 s) -> i32}. */
        public static final String STRING_PAD_RIGHT = "__souther_string_pad_right";
        /** {@code (i32 s, i32 descriptor) -> i32}. */
        public static final String STRING_CHARACTERS = "__souther_string_characters";
        /** {@code (i32 s, i32 descriptor) -> i32}. */
        public static final String STRING_CODE_POINTS = "__souther_string_code_points";
        /** {@code (i32 a, i32 b) -> i32}. */
        public static final String INT_ADD = "__souther_int_add";
        /** {@code (i32 a, i32 b) -> i32}. */
        public static final String INT_SUBTRACT = "__souther_int_subtract";
        /** {@code (i32 a, i32 b) -> i32}. */
        public static final String INT_MULTIPLY = "__souther_int_multiply";
        /** {@code (i32 a, i32 b) -> i32}. */
        public static final String INT_COMPARE = "__souther_int_compare";
        /** {@code (i32 dividend, i32 divisor) -> i32}. */
        public static final String INT_FLOOR_MOD = "__souther_int_floor_mod";
        /** {@code (i32 dividend, i32 divisor, i32 absent) -> i32}. */
        public static final String INT_DIVIDE = "__souther_int_divide";
        /** {@code (i32 dividend, i32 divisor, i32 absent) -> i32}. */
        public static final String INT_TRUNCATING_REMAINDER = "__souther_int_remainder";
        /** {@code (i32 s, i32 absent) -> i32}. */
        public static final String STRING_TO_INT = "__souther_string_to_int";
        /** {@code (i32 index, i32 xs) -> i32}. */
        public static final String LIST_GET = "__souther_list_at";
        /** {@code (i32 p, i32 xs) -> i32}. */
        public static final String LIST_FIND = "__souther_list_find";
        /** {@code (i32 a, i32 b) -> i32}. */
        public static final String DECIMAL_ADD = "__souther_decimal_add";
        /** {@code (i32 a, i32 b) -> i32}. */
        public static final String DECIMAL_SUBTRACT = "__souther_decimal_subtract";
        /** {@code (i32 a, i32 b) -> i32}. */
        public static final String DECIMAL_MULTIPLY = "__souther_decimal_multiply";
        /** {@code (i32 a, i32 b, i32 scale, i32 mode, i32 absent) -> i32}. */
        public static final String DECIMAL_DIVIDE = "__souther_decimal_divide";
        /** {@code (i32 scale, i32 mode, i32 d) -> i32}. */
        public static final String DECIMAL_ROUND = "__souther_decimal_round";
        /** {@code (i32 mode, i32 d) -> i32}. */
        public static final String DECIMAL_TO_INT = "__souther_decimal_to_int";
        /** {@code (i32 n) -> i32}. */
        public static final String DECIMAL_FROM_INT = "__souther_decimal_from_int";
        /** {@code (i32 a, i32 b) -> i32}. */
        public static final String DECIMAL_COMPARE = "__souther_decimal_compare";
        /** {@code (i32 cell) -> i32}: the unary {@code -} on an amount. */
        public static final String DECIMAL_NEGATE = "__souther_decimal_negate";
        /**
         * {@code (i32 n) -> i32}: {@code Rational.fromInt}, and an {@code Int} read at its exact
         * value by an operator with a {@code Rational} on the other side.
         */
        public static final String RATIONAL_FROM_INT = "__souther_rational_from_int";
        /**
         * {@code (i32 d) -> i32}: {@code Rational.fromDecimal}, and a {@code Decimal} read at its
         * exact value by an operator.
         */
        public static final String RATIONAL_FROM_DECIMAL = "__souther_rational_from_decimal";
        /** {@code (i32 r, i32 absent) -> i32}. */
        public static final String RATIONAL_TO_WHOLE_NUMBER = "__souther_rational_to_whole_number";
        /** {@code (i32 r, i32 absent) -> i32}. */
        public static final String RATIONAL_TO_FINITE_DECIMAL =
                "__souther_rational_to_finite_decimal";
        /** {@code (i32 mode, i32 r) -> i32}. */
        public static final String RATIONAL_TO_INT = "__souther_rational_to_int";
        /** {@code (i32 scale, i32 mode, i32 r) -> i32}. */
        public static final String RATIONAL_TO_DECIMAL = "__souther_rational_to_decimal";
        /** {@code (i32 a, i32 b) -> i32}: {@code Rational.add} and the {@code +} operator. */
        public static final String RATIONAL_ADD = "__souther_rational_add";
        /** {@code (i32 a, i32 b) -> i32}: {@code Rational.subtract} and the {@code -} operator. */
        public static final String RATIONAL_SUBTRACT = "__souther_rational_subtract";
        /** {@code (i32 a, i32 b) -> i32}: {@code Rational.multiply} and the {@code *} operator. */
        public static final String RATIONAL_MULTIPLY = "__souther_rational_multiply";
        /** {@code (i32 a, i32 b) -> i32}: {@code Rational.divide} and the {@code /} operator. */
        public static final String RATIONAL_DIVIDE = "__souther_rational_divide";
        /** {@code (i32 a, i32 b) -> i32}. */
        public static final String RATIONAL_COMPARE = "__souther_rational_compare";
        /** {@code (i32 cell) -> i32}: the unary {@code -} on an exact quotient. */
        public static final String RATIONAL_NEGATE = "__souther_rational_negate";
        /** {@code (i32 days, i32 d) -> i32}. */
        public static final String DATE_ADD_DAYS = "__souther_date_add_days";
        /** {@code (i32 months, i32 d) -> i32}. */
        public static final String DATE_ADD_MONTHS = "__souther_date_add_months";
        /** {@code (i32 years, i32 d) -> i32}. */
        public static final String DATE_ADD_YEARS = "__souther_date_add_years";
        /** {@code (i32 from, i32 to) -> i32}. */
        public static final String DATE_DAYS_BETWEEN = "__souther_date_days_between";
        /** {@code (i32 d) -> i32}. */
        public static final String DATE_YEAR = "__souther_date_year";
        /** {@code (i32 d) -> i32}. */
        public static final String DATE_MONTH = "__souther_date_month";
        /** {@code (i32 d) -> i32}. */
        public static final String DATE_DAY = "__souther_date_day";
        /** {@code (i32 year, i32 month, i32 day, i32 absent) -> i32}. */
        public static final String DATE_FROM_PARTS = "__souther_date_from_parts";
        /** {@code (i32 hour, i32 minute, i32 second, i32 absent) -> i32}. */
        public static final String TIME_FROM_PARTS = "__souther_time_from_parts";
        /** {@code (i32 t) -> i32}. */
        public static final String TIME_HOUR = "__souther_time_hour";
        /** {@code (i32 t) -> i32}. */
        public static final String TIME_MINUTE = "__souther_time_minute";
        /** {@code (i32 t) -> i32}. */
        public static final String TIME_SECOND = "__souther_time_second";
        /** {@code (i32 by, i32 dt) -> i32}. */
        public static final String DATETIME_ADD_MINUTES = "__souther_datetime_add_minutes";
        /** {@code (i32 by, i32 dt) -> i32}. */
        public static final String DATETIME_ADD_HOURS = "__souther_datetime_add_hours";
        /** {@code (i32 from, i32 to) -> i32}. */
        public static final String DATETIME_MINUTES_BETWEEN = "__souther_datetime_minutes_between";
        /** {@code (i32 dt) -> i32}. */
        public static final String DATETIME_TO_DATE = "__souther_datetime_to_date";
        /** {@code (i32 dt) -> i32}. */
        public static final String DATETIME_TO_TIME = "__souther_datetime_to_time";
        /** {@code (i32 d, i32 t) -> i32}. */
        public static final String DATETIME_FROM_PARTS = "__souther_datetime_from_parts";
        /** {@code (i32 xs, i32 descriptor) -> i32}. */
        public static final String LIST_SORT = "__souther_list_sort";
        /** {@code (i32 key, i32 xs, i32 descriptor, i32 keys) -> i32}. */
        public static final String LIST_SORT_BY = "__souther_list_sort_by";
        /** {@code (i32 xs) -> i32}. */
        public static final String LIST_MAX = "__souther_list_max";
        /** {@code (i32 xs) -> i32}. */
        public static final String LIST_MIN = "__souther_list_min";
        /** {@code (i32 xs) -> i32}. */
        public static final String LIST_LENGTH = "__souther_list_size";
        /** {@code (i32 xs, i32 descriptor) -> i32}. */
        public static final String LIST_REVERSE = "__souther_list_reverse";
        /** {@code (i32 xs) -> i32}. */
        public static final String LIST_SUM = "__souther_list_sum";
        /** {@code (i32 xs) -> i32}. */
        public static final String LIST_PRODUCT = "__souther_list_product";
        /** {@code (i32 from, i32 to, i32 descriptor) -> i32}. */
        public static final String LIST_RANGE_INCLUSIVE = "__souther_list_range";
        /** {@code (i32 descriptor) -> i32}. */
        public static final String SET_EMPTY = "__souther_set_empty";
        /** {@code (i32 value, i32 descriptor) -> i32}. */
        public static final String SET_SINGLETON = "__souther_set_singleton";
        /** {@code (i32 value, i32 s, i32 descriptor) -> i32}. */
        public static final String SET_INSERT = "__souther_set_insert";
        /** {@code (i32 value, i32 s, i32 descriptor) -> i32}. */
        public static final String SET_REMOVE = "__souther_set_remove";
        /** {@code (i32 value, i32 s) -> i32}. */
        public static final String SET_CONTAINS = "__souther_set_contains";
        /** {@code (i32 a, i32 b, i32 descriptor) -> i32}. */
        public static final String SET_UNION = "__souther_set_union";
        /** {@code (i32 a, i32 b, i32 descriptor) -> i32}. */
        public static final String SET_INTERSECTION = "__souther_set_intersection";
        /** {@code (i32 a, i32 b, i32 descriptor) -> i32}. */
        public static final String SET_DIFFERENCE = "__souther_set_difference";
        /** {@code (i32 s, i32 descriptor) -> i32}. */
        public static final String SET_TO_LIST = "__souther_set_to_list";
        /** {@code (i32 xs, i32 descriptor) -> i32}. */
        public static final String SET_FROM_LIST = "__souther_set_from_list";
        /** {@code (i32 collection) -> i32}: of a set or of a map. */
        public static final String IS_EMPTY = "__souther_is_empty";
        /** {@code (i32 collection) -> i32}: of a set or of a map. */
        public static final String SIZE = "__souther_size_of";
        /** {@code (i32 descriptor) -> i32}. */
        public static final String MAP_EMPTY = "__souther_map_empty";
        /** {@code (i32 key, i32 m) -> i32}. */
        public static final String MAP_GET = "__souther_map_get";
        /** {@code (i32 key, i32 m) -> i32}. */
        public static final String MAP_CONTAINS_KEY = "__souther_map_contains";
        /** {@code (i32 m, i32 descriptor) -> i32}. */
        public static final String MAP_KEYS = "__souther_map_keys";
        /** {@code (i32 m, i32 descriptor) -> i32}. */
        public static final String MAP_VALUES = "__souther_map_values";
        /** {@code (i32 key, i32 value, i32 descriptor) -> i32}. */
        public static final String MAP_SINGLETON = "__souther_map_singleton";
        /** {@code (i32 key, i32 value, i32 m, i32 descriptor) -> i32}. */
        public static final String MAP_INSERT = "__souther_map_insert";
        /** {@code (i32 key, i32 m, i32 descriptor) -> i32}. */
        public static final String MAP_REMOVE = "__souther_map_remove";
        /** {@code (i32 m, i32 descriptor) -> i32}. */
        public static final String MAP_TO_LIST = "__souther_map_to_list";
        /** {@code (i32 entries, i32 descriptor) -> i32}. */
        public static final String MAP_FROM_LIST = "__souther_map_from_list";
    }

    /** {@code (i32 left, i32 right, i32 descriptor) -> i32}: {@code List.append}, which is the
     *  {@code ++} operator on lists, answering a list of the type the descriptor names. On strings
     *  the operator is {@link Kernels#STRING_APPEND}. */
    public static final String LIST_APPEND = "__souther_list_append";

    /** {@code () -> ()}: forgets what an earlier call's decode found. */
    public static final String ISSUES_BEGIN = "__souther_issues_begin";

    /** {@code () -> i32}: how many issues this call's decode found. */
    public static final String ISSUES_COUNT = "__souther_issues_count";

    /** {@code () -> i64}: the issues as the answer a caller reads, packed. */
    public static final String ISSUES_WRITTEN = "__souther_issues_written";

    /** {@code (i64 value) -> i32}: a cell holding an {@code Int}. */
    public static final String INT = "__souther_int";

    /** {@code (i32 value) -> i32}: a cell holding a {@code Bool}. */
    public static final String BOOL = "__souther_bool";

    /** {@code (i32 ptr, i32 len) -> i32}: a cell holding a {@code String}. */
    public static final String STRING = "__souther_string";

    /** An amount a body wrote down, read from the text it was written as. */
    /** A field of a record, found by the name it goes by rather than by where it lies. */
    public static final String RECORD_NAMED = "__souther_record_named";

    public static final String DECIMAL_WRITTEN = "__souther_decimal_written";

    /** A day a body wrote down, read from the text it was written as. */
    public static final String DATE_WRITTEN = "__souther_date_written";

    /** A time of day a body wrote down, read from the text it was written as. */
    public static final String TIME_WRITTEN = "__souther_time_written";

    /** A day and a time together a body wrote down, read from the text it was written as. */
    public static final String DATETIME_WRITTEN = "__souther_datetime_written";

    /** A moment a body wrote down, read from the text it was written as. */
    public static final String INSTANT_WRITTEN = "__souther_instant_written";

    /**
     * {@code (i32 cell, i32 descriptor) -> i64}: a value written as the answer a caller reads,
     * answered packed.
     *
     * <p>Against the declared type and not against the value alone: the tag saying which case a
     * value is belongs where a sum was declared and nowhere else, and what a cell holds cannot say
     * whether the place it fills was declared as the sum or as the case.
     */
    public static final String WRITE = "__souther_write";

    /**
     * How a cell is laid out, for a value this compiler writes into static memory or reads without
     * a call.
     *
     * <p>A literal is the same value every time it is reached, so it is written once, as the cell
     * the runtime would have made, rather than made in the arena each time. And reading the number
     * an {@code Int} cell holds is one load, which a call does not need to be made for. Both rest on
     * the layout {@code runtime/src/value.rs} writes, which a test holds these to by asking the
     * runtime to make each cell and reading what it made.
     */
    public static final class Cell {

        private Cell() {
        }

        /** Where a cell's payload starts: after its tag and the word the tag makes something of. */
        public static final int PAYLOAD = 8;

        /** Where the word after the tag is: a length, a descriptor, a slot. */
        public static final int SECOND = 4;

        /** The value of a type with one value. The second word is which type. */
        public static final int TAG_UNIT = 0;

        /** An {@code Int}: sixty-four bits of payload. */
        public static final int TAG_INT = 1;

        /** A {@code Bool}: thirty-two bits of payload, one or zero. */
        public static final int TAG_BOOL = 2;

        /** A {@code String}: the second word is how many bytes, and the payload is the bytes. */
        public static final int TAG_STRING = 3;

        /** A value of a product type. The second word is which type, as it is of a unit. */
        public static final int TAG_RECORD = 4;

        /** A list: the payload is how many elements, and then where they are, which is read through
         *  {@link RuntimeAbi#LIST_ELEMENTS} and not off the cell. */
        public static final int TAG_LIST = 5;

        /** An option holding nothing. */
        public static final int TAG_NONE = 7;

        /** A block as a value: the second word is its slot, and the payload what it captured. */
        public static final int TAG_CLOSURE = 9;

        /** A {@code Decimal}. */
        public static final int TAG_DECIMAL = 13;

        /** A {@code Date}. */
        public static final int TAG_DATE = 14;

        /** A {@code Time}. */
        public static final int TAG_TIME = 15;

        /** A {@code DateTime}. */
        public static final int TAG_DATE_TIME = 16;

        /** An {@code Instant}. */
        public static final int TAG_INSTANT = 17;

        /** A {@code Rational}. */
        public static final int TAG_RATIONAL = 19;
    }

    /** The name a generated start thunk is given. It takes and answers nothing, as a start must. */
    public static final String START_THUNK = "__souther_start";

    /** The failure record's width in bytes. */
    public static final int FAILURE_BYTES = 28;

    /** The pointer half of a packed {@code (pointer, length)} answer. */
    public static int pointerOf(long packed) {
        return (int) packed;
    }

    /** The length half of a packed {@code (pointer, length)} answer. */
    public static int lengthOf(long packed) {
        return (int) (packed >>> 32);
    }

    /** Offset of the generation counter in the failure record. */
    public static final int FAILURE_OFF_GENERATION = 0;

    /** Offset of the reason code in the failure record. */
    public static final int FAILURE_OFF_REASON = 4;

    /** Offset of the descriptor id the reason is about. */
    public static final int FAILURE_OFF_DESCRIPTOR = 8;

    /** Offset of the first bounded word the reason carries. */
    public static final int FAILURE_OFF_AUX0 = 12;

    /** Offset of the second bounded word the reason carries. */
    public static final int FAILURE_OFF_AUX1 = 20;
}
