//! The Souther wasm runtime's ABI.
//!
//! What a linked module answers with is decided here and nowhere else. The Java linker copies
//! this crate's compiled module verbatim, appends its own definitions after it, and never reads a
//! code body — so every address, name and protocol a caller depends on is written in this file.
//!
//! # The arena
//!
//! One bump region above the static data. `arena_base` is not this crate's own static end: the
//! linker appends data segments after it, so the base is handed in by `__souther_runtime_init`
//! from a generated start thunk once every segment is placed.
//!
//! Reclaiming is the host's, on the rontolisp recipe: take a mark, allocate the input, call the
//! export, read the returned bytes out of memory, and only then reset. An export that returns a
//! string returns a live pointer into the arena, so a reset before the read frees what the caller
//! is about to look at.
//!
//! # Failure
//!
//! An abort writes a fixed-width record outside the arena and traps. The record is outside the
//! arena so that a host still has the reason after it resets; where a reason's word points at more
//! than it holds, it says whether that is in static memory, which outlives the reset, or in the
//! arena, which a host reads before it resets (see `__souther_abort`). The generation tells a
//! Souther abort from an ordinary wasm fault — a caller snapshots it before the call and reads the
//! record only when it differs afterwards, and a host whose supplied functions call back in keeps
//! the last generation it has told a caller of instead, since the innermost call that ended reads
//! the record first.

#![no_std]

extern crate alloc as heap;

mod captures;
mod clauses;
mod decimal;
mod descriptor;
mod issues;
mod kernel;
mod json;
mod notation;
mod order;
mod rational;
mod temporal;
mod text;
mod tree;
mod typed;
mod value;

use core::panic::PanicInfo;

/// A wasm page, in bytes.
const PAGE: usize = 65536;

/// What this module's callers are compiled against. A linker that reads a different number is
/// looking at a runtime it was not built for.
///
/// Raised to 4 when the reason vocabulary stopped naming Souther's own abort semantics a second
/// time and started only representing `souther.compiler.abort.AbortKind` (issue #23): several
/// reason numbers kept their value but changed what they mean (5 generalised from `Int` overflow
/// alone to every `REQUIRED_FORM_HAS_NO_PLACE` case, 7 from a match falling through alone to any
/// internal invariant breaking, 8 and 9 were renamed to the language's own names), and 11 is new.
///
/// Raised to 5 when what `__souther_string_matches` is told became the image of the pattern's
/// machine that notation-199x writes, in place of the compiler's own list of steps: a module
/// linked by the older compiler would hand this runtime steps it reads as an image.
///
/// Raised to 6 when a body began to read a cell's payload itself and to place literals in static
/// memory as the cells this runtime makes, so the layout of a cell became part of what the two
/// sides agree on; and when a walk began to grow a map in place, and to add one value to a list
/// without a list of one around it.
///
/// Raised to 7 when a call could end for a reason it could not before, `NO_SUCH_TYPE`, which a host
/// naming reasons by the numbers of 6 would not know.
///
/// Raised to 8 when an issue became Raoh's, with a message key and the metadata its constraint
/// carries, and a descriptor of a type with rules came to point at what each rule is reported as.
///
/// Raised to 9 when `++` stopped having entries of its own (issue #26): on strings it is
/// `__souther_string_append` and on lists `__souther_list_append`, the operations `String.append`
/// and `List.append` already were, and `__souther_concat` and `__souther_list_concat` are gone.
///
/// Raised to 10 when a list came to point at its elements rather than hold them, read through
/// `__souther_list_elements`, and a set and a map changed one member at a time came to be held as a
/// tree, so that changing one from a walk costs as much as the JVM's persistent collections do.
///
/// Raised to 11 when a `Rational` came to be a value here, held in a cell of its own and read
/// through the `__souther_rational_*` functions, and `/` came to answer one: `__souther_divide` and
/// `__souther_decimal_divide_by`, which answered `/` as a truncated `Int` and a rounded `Decimal`,
/// are gone, the language having answered an exact quotient since before either was reachable.
///
/// Raised to 12 when a call this runtime ends came to be left through `__souther_end_call`, whose
/// body a component's link replaces with a throw (issue #41), and a component's lifted result came
/// to be a `result<string, ended>`: `__souther_lift_area` writes which case it is before the
/// string, into one static area rather than the arena, and `__souther_lift_ended` writes the other
/// case there from the record.
///
/// Raised to 13 when what reads, writes and orders a value of a type came to be named by the type's
/// descriptor rather than chosen here by its kind (issue #44): the sixteen bytes before a descriptor
/// hold the slots of its reader, its writer and its order, each filled only where the program asks
/// for it; a constraint names the slot of what evaluates it where it named its rule; and
/// `__souther_runtime_init` is handed the descriptors the program holds for the primitives, which
/// this runtime no longer holds itself.
///
/// Raised to 14 when `host_call` stopped being handed a buffer and came to answer where the answer
/// is and how long, packed as `__souther_host_call` answers them (issue #62). A buffer the answer
/// did not fit meant a second call, which ran what was supplied a second time.
///
/// Raised to 15 when a call could end for a reason it could not before, `INVALID_HOST_ANSWER`
/// (issue #63), whose record points at the behavior's name and at the issues, raised by
/// `__souther_read_answer`, which an injected behavior's answer came to be read through, and a
/// component's `ended` came to carry the two as its `invalid-answer` beside the reason.
///
/// Raised to 16 when the word before a descriptor's operations came to say where a value of its
/// type lies when it crosses typed (`typed`), and a typed component's lifted functions came to be
/// handed core values and to answer through `__souther_typed_answered`, `__souther_typed_refused`
/// and `__souther_typed_ended` (issue #73).
///
/// Raised to 17 when a set of alternatives came to point at an index of its cases, so that which
/// case a value is is read off the value once and not asked of each case in turn (issue #77), and
/// `__souther_classify` came to answer the same of any table of leaves a program writes. The bytes
/// before a descriptor came to be twenty-four, two more saying where the index of its names and the
/// index of its cases are, so a key's field, a tag's case and a value's case are found by one
/// lookup, and an index is carried only by a type the program asks that of.
///
/// At 18 a component's `ended`, the JSON one and the typed one, carries the whole record — the
/// reason, the descriptor, both words, and the words the model wrote where it wrote some — so a
/// component's host is told what a core module's host reads, and the lifted result's words moved.
const ABI_VERSION: u32 = 18;

/// The address the failure record lives at, filled in by `__souther_runtime_init` — it sits
/// between the appended static data and the arena, so it is not known until link time.
static mut FAILURE: usize = 0;

/// The first byte the arena may hand out.
static mut ARENA_BASE: usize = 0;

/// The first byte the arena has not handed out.
static mut ARENA_TOP: usize = 0;

/// The failure record's width in bytes: generation, reason, descriptor, aux0, aux1.
const FAILURE_BYTES: usize = 4 + 4 + 4 + 8 + 8;

/// What the failure record and the arena's own base start at. Only those: an allocation is handed
/// out exactly as long as it was asked for, so that a run of text written piece by piece is one
/// run rather than pieces with gaps between them. A wasm load does not require its address to be
/// aligned, and every payload here is read and written as unaligned anyway.
const ALIGN: usize = 8;

/// Places the arena above everything the link put in static memory.
///
/// The generated start thunk calls this with the end of the last data segment the linker wrote.
/// The failure record is taken from there, and the arena begins after it. Runs before any export
/// does, because a start function runs at instantiation.
///
/// It is handed too where the program's descriptors of the primitives are (`descriptor::primitive`),
/// or nothing where the program holds none.
#[no_mangle]
pub unsafe extern "C" fn __souther_runtime_init(static_end: u32, primitives: u32) {
    descriptor::held_primitives(primitives);
    let failure = align_up(static_end as usize);
    FAILURE = failure;
    let base = align_up(failure + FAILURE_BYTES);
    ARENA_BASE = base;
    ARENA_TOP = base;
    core::ptr::write_bytes(failure as *mut u8, 0, FAILURE_BYTES);
}

/// Hands out `size` zeroed bytes, growing memory when the arena has run past what is mapped.
///
/// Named for rontolisp's host contract: a host that already stages `(ptr, len)` strings for a
/// rontolisp module stages them for this one the same way.
#[no_mangle]
pub unsafe extern "C" fn __ronto_alloc(size: u32) -> u32 {
    let start = ARENA_TOP;
    // Past the last address there is, the end wraps round to a small one and would read as room
    // already mapped: an arena that ran out has to say so rather than hand out what it already has.
    let Some(end) = start.checked_add(size as usize) else {
        __souther_abort(REASON_OUT_OF_MEMORY, 0, size as u64, 0);
    };
    if end > memory_bytes() {
        // At least as much again as there is, and not only what this allocation is short of. An
        // engine may move all of memory to grow it, so growing by what each allocation lacks makes
        // an arena that climbs a page at a time cost the square of how far it climbs: a call
        // reading a list of sixteen thousand elements took twenty seconds the first time and a
        // fifth of a second after, once memory was wide enough.
        let short = (end - memory_bytes()).div_ceil(PAGE);
        let wanted = short.max(core::arch::wasm32::memory_size(0));
        if core::arch::wasm32::memory_grow(0, wanted) == usize::MAX
            && core::arch::wasm32::memory_grow(0, short) == usize::MAX
        {
            __souther_abort(REASON_OUT_OF_MEMORY, 0, size as u64, 0);
        }
    }
    ARENA_TOP = end;
    core::ptr::write_bytes(start as *mut u8, 0, size as usize);
    start as u32
}

/// The first byte the arena has not handed out, for whoever is writing a run of text and wants to
/// know where it began or how far it has got.
pub(crate) unsafe fn next_free() -> u32 {
    ARENA_TOP as u32
}

/// Gives back what the arena handed out past `top`, where the last allocation ended past it and
/// nothing after it is still wanted: text grown in place by doubling ends with room it never wrote.
pub(crate) unsafe fn give_back_past(top: u32) {
    let top = top as usize;
    if top >= ARENA_BASE && top <= ARENA_TOP {
        ARENA_TOP = top;
    }
}

/// The arena's current top, for a caller that means to pop back to it.
#[no_mangle]
pub unsafe extern "C" fn __ronto_alloc_mark() -> u32 {
    ARENA_TOP as u32
}

/// Pops the arena back to a mark. A mark below the base, or above the current top, is a caller
/// error rather than a value to act on.
#[no_mangle]
pub unsafe extern "C" fn __ronto_alloc_reset(mark: u32) {
    let mark = mark as usize;
    if mark < ARENA_BASE || mark > ARENA_TOP {
        __souther_abort(REASON_BAD_MARK, 0, mark as u64, ARENA_TOP as u64);
    }
    ARENA_TOP = mark;
    arena_popped();
}

/// Where the string a call answered with is, as the `ok` of the `result<string, ended>` a
/// component reads a call's outcome as.
///
/// The canonical ABI reads that result out of an area in this memory rather than off the stack: a
/// byte saying which case it is, and from the eighth byte on what the case holds, the `err`'s
/// words being eight bytes wide.
#[no_mangle]
pub unsafe extern "C" fn __souther_lift_area(at: u32, length: u32) -> u32 {
    let area = lifted(LIFTED_ANSWERED);
    core::ptr::write_unaligned((area + LIFTED_OK_AT) as *mut u32, at);
    core::ptr::write_unaligned((area + LIFTED_OK_LENGTH) as *mut u32, length);
    area
}

/// Why the call just ended, as the `err` of the result [`__souther_lift_area`] answers the `ok`
/// of: `record ended { reason: u32, descriptor: u32, aux0: u64, aux1: u64, said: option<string>,
/// invalid-answer: option<invalid-answer> }` — the whole record — where `said` is there only for
/// `UNREACHABLE_REACHED`, the words the model wrote, and `record invalid-answer { behavior:
/// string, issues: string }` only for `INVALID_HOST_ANSWER`.
///
/// Read from the record, which is the one place a call's reason is kept: what left the call says
/// only that it was left. The strings are where the record's `aux0` and `aux1` say, written
/// before the call was left, so nothing is handed out here.
#[no_mangle]
pub unsafe extern "C" fn __souther_lift_ended() -> u32 {
    let area = lifted(LIFTED_ENDED);
    core::ptr::write_bytes((area + 1) as *mut u8, 0, LIFTED_BYTES - 1);
    let reason = core::ptr::read((FAILURE + OFF_REASON) as *const u32);
    let aux0 = core::ptr::read_unaligned((FAILURE + OFF_AUX0) as *const u64);
    let aux1 = core::ptr::read_unaligned((FAILURE + OFF_AUX1) as *const u64);
    core::ptr::write_unaligned((area + LIFTED_REASON) as *mut u32, reason);
    core::ptr::write_unaligned(
        (area + LIFTED_DESCRIPTOR) as *mut u32,
        core::ptr::read((FAILURE + OFF_DESCRIPTOR) as *const u32),
    );
    core::ptr::write_unaligned((area + LIFTED_AUX0) as *mut u64, aux0);
    core::ptr::write_unaligned((area + LIFTED_AUX1) as *mut u64, aux1);
    if reason == REASON_UNREACHABLE_REACHED {
        core::ptr::write((area + LIFTED_SAID) as *mut u8, 1);
        core::ptr::write_unaligned((area + LIFTED_SAID_AT) as *mut u32, aux0 as u32);
        core::ptr::write_unaligned((area + LIFTED_SAID_LENGTH) as *mut u32, aux1 as u32);
    }
    let invalid = reason == REASON_INVALID_HOST_ANSWER;
    core::ptr::write((area + LIFTED_INVALID_ANSWER) as *mut u8, invalid as u8);
    if invalid {
        let behavior = aux0;
        let issues = aux1;
        core::ptr::write_unaligned((area + LIFTED_BEHAVIOR_AT) as *mut u32, behavior as u32);
        core::ptr::write_unaligned(
            (area + LIFTED_BEHAVIOR_LENGTH) as *mut u32,
            (behavior >> 32) as u32,
        );
        core::ptr::write_unaligned((area + LIFTED_ISSUES_AT) as *mut u32, issues as u32);
        core::ptr::write_unaligned(
            (area + LIFTED_ISSUES_LENGTH) as *mut u32,
            (issues >> 32) as u32,
        );
    }
    area
}

/// The case of a lifted result that holds the answer.
const LIFTED_ANSWERED: u8 = 0;
/// The case of a lifted result that holds why the call ended.
const LIFTED_ENDED: u8 = 1;

// Where each word of a lifted result lies, from the case byte at the start of the area: the
// canonical ABI's layout of `result<string, ended>`, which a component's host reads, and which
// `TheLiftedResultLiesWhereTheCanonicalAbiLaysItTest` holds these to.
/// The `ok`'s string: where it is.
const LIFTED_OK_AT: u32 = 8;
/// The `ok`'s string: how long it is.
const LIFTED_OK_LENGTH: u32 = 12;
/// The `err`'s reason.
const LIFTED_REASON: u32 = 8;
/// The `err`'s descriptor.
const LIFTED_DESCRIPTOR: u32 = 12;
/// The `err`'s first word.
const LIFTED_AUX0: u32 = 16;
/// The `err`'s second word.
const LIFTED_AUX1: u32 = 24;
/// The byte saying whether the `err` carries the words the model wrote.
const LIFTED_SAID: u32 = 32;
/// Those words: where they are.
const LIFTED_SAID_AT: u32 = 36;
/// Those words: how long they are.
const LIFTED_SAID_LENGTH: u32 = 40;
/// The byte saying whether the `err` carries an invalid answer.
const LIFTED_INVALID_ANSWER: u32 = 44;
/// The invalid answer's behavior: where its name is.
const LIFTED_BEHAVIOR_AT: u32 = 48;
/// The invalid answer's behavior: how long its name is.
const LIFTED_BEHAVIOR_LENGTH: u32 = 52;
/// The invalid answer's issues: where they are.
const LIFTED_ISSUES_AT: u32 = 56;
/// The invalid answer's issues: how long they are.
const LIFTED_ISSUES_LENGTH: u32 = 60;
/// How long a lifted result is: the larger case's, the `err`.
const LIFTED_BYTES: usize = 64;

/// Where a lifted result is written: [`LIFTED_BYTES`], aligned to eight as the `err`'s words are.
///
/// Static and not the arena's, because writing an outcome must not be able to fail. The call may
/// have ended because nothing more could be handed out, and answering why by handing something out
/// would end it a second time, outside anything that would catch it. One area is enough: a
/// component's caller reads the result before the post-return, and no call begins before that.
static mut LIFTED: [u64; LIFTED_BYTES / 8] = [0; LIFTED_BYTES / 8];

/// The result area, saying which case it holds.
unsafe fn lifted(case: u8) -> u32 {
    let area = core::ptr::addr_of_mut!(LIFTED) as u32;
    core::ptr::write(area as *mut u8, case);
    area
}

/// Pops the arena back to where it began.
///
/// What a call left behind lives until the caller has read the answer, and nothing lives past
/// that. A component says when that moment is — it is the post-return — so this is the whole of
/// what a call has to be given back.
#[no_mangle]
pub unsafe extern "C" fn __souther_arena_rewind() {
    ARENA_TOP = ARENA_BASE;
    arena_popped();
}

/// Forgets everything this crate keeps between calls that lives in the arena, as the arena is
/// popped.
///
/// The one place such state ends, and the only two ways the arena is popped both come here, so
/// what is kept is never read after the memory under it has been handed out again. Not left to the
/// next call to set straight: a caller that pops and then reaches the runtime some other way than
/// through an export's start would otherwise read, or write through, memory that is something
/// else's by then.
unsafe fn arena_popped() {
    kernel::forget_kept_pattern();
    issues::forget();
    text::forget();
}

/// What the canonical ABI allocates and reallocates with.
///
/// A component host lowers a string argument into this memory before the call and reads the
/// answer out of it after, and this is what it does both through. The arena hands out a fresh run
/// and the old one is copied into it: an allocator that hands back what it was given cannot also
/// be the one handing out the run being written next to it, and the arena is a bump pointer. What
/// is left over goes back at the post-return, which is when the whole call goes back.
///
/// Where memory cannot hold what is lowered, the call it was lowered for never begins: this runs
/// before any lifted function does, so nothing catches what ends it, and the host is told the call
/// failed as it would be of a trap. The component model lets a realloc answer a place or fail the
/// call, nothing else.
///
/// What it hands out begins where `align` says, nothing included: the canonical ABI checks the
/// alignment of what a realloc answers whatever its size, and a host reading the two words a
/// lowered call answers in from an address that is not a multiple of four traps.
#[no_mangle]
pub unsafe extern "C" fn cabi_realloc(
    original: u32,
    original_size: u32,
    align: u32,
    wanted: u32,
) -> u32 {
    let held = alloc_aligned(wanted, align);
    if original != 0 && original_size != 0 {
        let taken = if original_size < wanted { original_size } else { wanted };
        core::ptr::copy_nonoverlapping(original as *const u8, held as *mut u8, taken as usize);
    }
    held
}

/// Where the failure record is. A host reads it after a trap; a linker needs it to lay out
/// nothing, so this is the only way to find it.
#[no_mangle]
pub unsafe extern "C" fn __souther_failure_addr() -> u32 {
    FAILURE as u32
}

/// The generation the failure record carries now. A caller snapshots this before a call and
/// compares afterwards: a trap with an unchanged generation came from wasm, not from Souther.
#[no_mangle]
pub unsafe extern "C" fn __souther_failure_generation() -> u32 {
    core::ptr::read((FAILURE + OFF_GENERATION) as *const u32)
}

/// What this module answers as. Read before anything else is trusted about it.
#[no_mangle]
pub extern "C" fn __souther_abi_version() -> u32 {
    ABI_VERSION
}

/// Ends the call with a reason the host can name.
///
/// The record is written before the trap and holds only fixed-width values, so a host that resets
/// the arena on its way to building a diagnostic still has the reason. `descriptor` names the type
/// the reason is about, in the generated descriptor table; the two `aux` words carry whatever the
/// reason itself needs, bounded. A word may point at text, packed as where it is and how long:
/// `UNREACHABLE_REACHED`'s reason and `INVALID_HOST_ANSWER`'s behavior are in static memory and
/// are there after the reset, and `INVALID_HOST_ANSWER`'s issues are in the arena and are not, so
/// a host reads them before it resets — which a host reading the record at all does, since the
/// call that ended is its own until it resets.
#[no_mangle]
pub unsafe extern "C" fn __souther_abort(reason: u32, descriptor: u32, aux0: u64, aux1: u64) -> ! {
    let generation = core::ptr::read((FAILURE + OFF_GENERATION) as *const u32);
    core::ptr::write((FAILURE + OFF_GENERATION) as *mut u32, generation.wrapping_add(1));
    core::ptr::write((FAILURE + OFF_REASON) as *mut u32, reason);
    core::ptr::write((FAILURE + OFF_DESCRIPTOR) as *mut u32, descriptor);
    core::ptr::write_unaligned((FAILURE + OFF_AUX0) as *mut u64, aux0);
    core::ptr::write_unaligned((FAILURE + OFF_AUX1) as *mut u64, aux1);
    __souther_end_call()
}

/// Leaves a call whose reason the record now holds.
///
/// A function of its own, under a name, so that how a call is left is chosen where the module is
/// linked and not here. A core module traps, and its host reads the record out of memory. A
/// component's link puts a throw in this body's place, which the lifted function the call came in
/// through catches, and answers with what the record holds ([`__souther_lift_ended`]): a component
/// that has trapped cannot be asked anything again, its memory included.
///
/// It carries nothing. Why the call ended is the record's to say, for a core module's host and a
/// component's lifted function alike, and this says only that the call is being left.
#[no_mangle]
#[inline(never)]
pub extern "C" fn __souther_end_call() -> ! {
    core::arch::wasm32::unreachable()
}

#[link(wasm_import_module = "souther")]
extern "C" {
    /// The one crossing out of the module.
    ///
    /// Answers where the encoded answer is and its length, packed as the low and high halves of an
    /// `i64`. The host puts the answer in the arena through `__ronto_alloc`, once it knows how long
    /// it is, so one call reaches the behavior once: a buffer offered ahead of the answer has to be
    /// offered again when it is too short, and the call made again runs the behavior again.
    ///
    /// The host moves the bump pointer only through the allocator, and only while this call is
    /// being made, which is where this module would have allocated the answer itself.
    fn host_call(behavior_id: u32, in_ptr: u32, in_len: u32) -> u64;
}

/// Reaches an injected behavior.
///
/// Answers the arena pointer the encoded answer sits at, and its length, packed as the low and
/// high halves of an `i64` — one result rather than a pair, so a call site keeps no scratch.
#[no_mangle]
pub unsafe extern "C" fn __souther_host_call(behavior_id: u32, in_ptr: u32, in_len: u32) -> u64 {
    host_call(behavior_id, in_ptr, in_len)
}

/// Applies a block to one value, from inside this crate.
///
/// A block is a function taking what it was written among ahead of what it is applied to, so what
/// goes through the table is the pair.
#[no_mangle]
pub unsafe extern "C" fn __souther_call_block(closure: u32, argument: u32) -> u32 {
    let target: extern "C" fn(u32, u32) -> u32 =
        core::mem::transmute(value::__souther_closure_slot(closure) as usize);
    target(value::__souther_closure_captured(closure), argument)
}

/// Reaches a generated function through the module's function table.
///
/// The table is the one thing a generated definition and this crate both write into — a closure's
/// cell holds the slot its body sits in, and a descriptor holds the slot that checks a type's
/// invariant — so it is declared here and exported, rather than left to whatever table a
/// recompilation of this crate happened to produce. On wasm32 a function pointer is its table
/// slot, which is what makes the transmute the call it looks like.
///
/// The argument and the answer are both an arena pointer: everything a generated body passes is.
#[no_mangle]
pub unsafe extern "C" fn __souther_call_slot(slot: u32, argument: u32) -> u32 {
    let target: extern "C" fn(u32) -> u32 = core::mem::transmute(slot as usize);
    target(argument)
}

/// Offsets into the failure record. A host reads it as five fields at these, little-endian.
const OFF_GENERATION: usize = 0;
const OFF_REASON: usize = 4;
const OFF_DESCRIPTOR: usize = 8;
const OFF_AUX0: usize = 12;
const OFF_AUX1: usize = 20;

// Two families of reason live in this one number space, and only one of them is this crate's own
// to define. `REQUIRED_FORM_HAS_NO_PLACE`, `DIVISION_BY_ZERO`, `INVARIANT_NOT_HELD`,
// `UNREACHABLE_REACHED`, `INVALID_BOUNDS` and `ENSURES_NOT_HELD` represent
// `souther.compiler.abort.AbortKind` — a Souther program ending without a value, for a reason the
// specification states as its own. Which number each gets is decided once, by
// `souther.wasm.abi.WasmAbortMapping`, and repeated here as the same number under the same name so
// that raising one and reading it agree; nothing here may raise a Souther program abort under a
// name `WasmAbortMapping` does not also use for it (`TheTwoSidesOfAReasonAgreeOnItsNumberTest`
// holds both sides to that). `OUT_OF_MEMORY`, `BAD_MARK`, `MALFORMED_JSON`, `NOT_A_VALUE`,
// `BACKEND_INVARIANT_BROKEN`, `NO_SUCH_TYPE` and `INVALID_HOST_ANSWER` are this crate's own — a
// carrier failing to carry an answer through, a host breaking the contract of what it supplies, or
// this backend's own machinery reaching a state the checker settled it never would — and are this
// crate's to name (`souther.wasm.abi.WasmFault`'s siblings, never `AbortKind`'s).

/// The arena asked for more than the engine would map, where `aux0` is the size that did not fit,
/// or a `Decimal` or a `Rational` an operation always has an answer of had no place to be written
/// or no room to be worked out. A platform failure, not a Souther program ending without a value:
/// `WasmFault::OUT_OF_MEMORY`.
pub const REASON_OUT_OF_MEMORY: u32 = 1;
/// A reset was handed a mark the arena never issued. `aux0` is the mark, `aux1` the top. An ABI
/// failure by whoever calls this module, not a Souther program's own: `WasmFault::BAD_MARK`.
pub const REASON_BAD_MARK: u32 = 2;
/// What was handed in is not one JSON document: text that is not JSON, a string that is not UTF-8,
/// an object naming a member twice, or a run that does not lie in memory. `aux0` is where the
/// reading stopped. A boundary
/// failure carrying an argument in, not a Souther program's own: `WasmFault::MALFORMED_JSON`.
pub const REASON_MALFORMED_JSON: u32 = 3;
/// A value whose tag nothing here knows. What a decoder was handed never reaches this: a value is
/// made by generated code, so a tag no one knows means the emitter is wrong rather than the input.
/// An internal value-representation failure, not a Souther program's own: `WasmFault::NOT_A_VALUE`.
pub const REASON_NOT_A_VALUE: u32 = 4;
/// The value an operation would answer with, or a form its own semantics needs on the way there,
/// has no place in the type it is declared to be (spec
/// `an-operation-refuses-only-what-its-own-answer-has-no-place-for`): an `Int` sum, difference,
/// product or narrowing outside what an `Int` holds, a text longer than a `String` holds, a
/// temporal shift off the end of what it holds, or `String.repeat`'s, the padding operations' and
/// `List.rangeInclusive`'s count or span no answer could hold. Not a `Decimal` or a `Rational` the
/// runtime has no place to write, which every operation over them has an answer of.
/// `aux0`/`aux1` are what of, where the site has them.
/// Represents `AbortKind::REQUIRED_FORM_HAS_NO_PLACE`.
pub const REASON_REQUIRED_FORM_HAS_NO_PLACE: u32 = 5;
/// A division by zero, which the `/` operator treats as a model bug rather than a case.
/// Represents `AbortKind::DIVISION_BY_ZERO`.
pub const REASON_DIVISION_BY_ZERO: u32 = 6;
/// This backend, or the boundary between it and the compiler that emitted the module calling it,
/// reached a state the checker settled it never would: a match or an attempted construction fell
/// through every arm it lowered, or an ordinal this module was handed names no case the compiler
/// and this crate agreed on — a compiler bug or an ABI mismatch, never a Souther program's own
/// abort. A panic in this crate ends a call so too, with nothing in `descriptor`, `aux0` or `aux1`.
/// `WasmFault::BACKEND_INVARIANT_BROKEN`.
pub const REASON_BACKEND_INVARIANT_BROKEN: u32 = 7;
/// A value was made inside a behavior that its type says nothing may be. `aux0` is which of the
/// type's invariants it breaks. Represents `AbortKind::INVARIANT_NOT_HELD`.
pub const REASON_INVARIANT_NOT_HELD: u32 = 8;
/// A position the program said gets no value. `aux0` is where the reason it was written with is
/// and `aux1` how long it is — in static memory, so it is there after the arena has been reset.
/// Raised by generated code and named here so that the numbers are all in one list. Represents
/// `AbortKind::UNREACHABLE_REACHED`.
pub const REASON_UNREACHABLE_REACHED: u32 = 9;
/// The bounds an operation was given do not name the thing they are asked to name, independent of
/// what any answer would be: `String.slice` with an index the string has not got, or a
/// `toExclusive` before `fromInclusive`. `aux0`/`aux1` are what was asked for.
/// Represents `AbortKind::INVALID_BOUNDS`.
pub const REASON_INVALID_BOUNDS: u32 = 10;
/// A behavior's `ensures` did not hold of what it answered, whether the answer came from its body
/// or from a host. Raised by generated code, at the entry every call of the behavior goes through
/// (the Java `WasmCompiler`), with nothing in `descriptor`, `aux0` or `aux1`. Represents
/// `AbortKind::ENSURES_NOT_HELD`.
pub const REASON_ENSURES_NOT_HELD: u32 = 11;
/// A caller asked to read a value as a type under a number the module gives no type. `aux0` is
/// the number, `aux1` how many the module gives. Raised by generated code, and an ABI failure by
/// whoever calls this module, as `BAD_MARK` is: `WasmFault::NO_SUCH_TYPE`.
pub const REASON_NO_SUCH_TYPE: u32 = 12;
/// What a host answered for an injected behavior is not a value of the type the behavior declares.
/// `descriptor` is the answer's type. `aux0` is the behavior's name, in static memory, and `aux1`
/// what the reading found, written as a refused call's issues are and in the arena until the
/// caller resets; each packed as where it is in the low half and how long in the high half.
/// Raised by generated code, and the host's contract broken rather than the caller's arguments or
/// a Souther program's own abort: `WasmFault::INVALID_HOST_ANSWER`.
pub const REASON_INVALID_HOST_ANSWER: u32 = 13;

/// The arena, as what `alloc` allocates from: for notation-199x, and for the text this crate
/// builds to hand to it.
///
/// Nothing is given back one allocation at a time: what a call made goes back with the arena when
/// the caller pops it, so `dealloc` does nothing. What the library builds lives no longer than the
/// call that asked for it, and nothing here keeps any of it past that call.
///
/// The arena hands out exactly what it is asked for, so that a run written piece by piece stays
/// one run, and an alignment is taken through [`alloc_aligned`], which pads first. A caller writing
/// a run therefore asks the library for nothing between its first piece and its last.
struct Arena;

unsafe impl core::alloc::GlobalAlloc for Arena {
    unsafe fn alloc(&self, layout: core::alloc::Layout) -> *mut u8 {
        alloc_aligned(layout.size() as u32, layout.align() as u32) as *mut u8
    }

    unsafe fn dealloc(&self, _at: *mut u8, _layout: core::alloc::Layout) {}

    /// Grows in place where the allocation is the last the arena handed out, which is what a
    /// string being built usually is, and moves it otherwise.
    unsafe fn realloc(&self, at: *mut u8, layout: core::alloc::Layout, wanted: usize) -> *mut u8 {
        if at as usize + layout.size() == ARENA_TOP && wanted >= layout.size() {
            let _ = __ronto_alloc((wanted - layout.size()) as u32);
            return at;
        }
        let moved = self.alloc(core::alloc::Layout::from_size_align_unchecked(wanted, layout.align()));
        let kept = if layout.size() < wanted { layout.size() } else { wanted };
        core::ptr::copy_nonoverlapping(at, moved, kept);
        moved
    }
}

#[global_allocator]
static ARENA: Arena = Arena;

/// The arena, for this crate's own modules. The exported name is the host's; this is the one a
/// caller inside the module writes, so that what a host contract is called and what the code says
/// stay one thing rather than two spellings of it.
///
/// What it hands out begins wherever the arena stands, since it hands out exactly what it is asked
/// for: a run written piece by piece stays one run, and a header has its payload right after it. So
/// what it answers is read a word at a time only through `read_unaligned` and `write_unaligned`.
/// What has to begin at a multiple of something — a slice, a place the component model reads —
/// comes from [`alloc_aligned`] or [`alloc_words`].
pub(crate) unsafe fn alloc(size: u32) -> u32 {
    __ronto_alloc(size)
}

/// How many bytes an allocation of `count` things `width` bytes each takes, after `header` bytes.
///
/// The one place a size is worked out from how many of something there are. Worked out in the
/// thirty-two bits an address is, a size past what one can say wrapped round to a small one, and
/// the room asked for was then less than what was written into it: a list of half a billion
/// eight-byte values asked for nothing at all. A size that cannot be said is more room than there
/// can ever be, so the call ends as one that ran out of it, as the arena ends one asking for
/// more than memory can grow to.
pub(crate) unsafe fn room(header: u32, count: u32, width: u32) -> u32 {
    match count.checked_mul(width).and_then(|bytes| bytes.checked_add(header)) {
        Some(bytes) => bytes,
        None => abort(REASON_OUT_OF_MEMORY, 0, count as u64, width as u64),
    }
}

/// Two sizes together, ending the call as [`room`] does where they cannot be said.
pub(crate) unsafe fn together(first: u32, second: u32) -> u32 {
    room(first, second, 1)
}

/// A run of `size` bytes beginning at a multiple of `align`, which is a power of two.
///
/// The one place an alignment is taken, by padding the arena up to it first. Every caller that
/// needs one comes here: the allocator the library allocates through, the component model's
/// realloc, and a slice of words.
pub(crate) unsafe fn alloc_aligned(size: u32, align: u32) -> u32 {
    let past = ARENA_TOP as u32 & (align - 1);
    if past != 0 {
        let _ = __ronto_alloc(align - past);
    }
    __ronto_alloc(size)
}

/// `count` words from the arena, as a slice: a slice of `u32` has to begin at a multiple of four,
/// which [`alloc`] does not.
pub(crate) unsafe fn alloc_words(count: usize) -> &'static mut [u32] {
    core::slice::from_raw_parts_mut(alloc_aligned(room(0, count as u32, 4), 4) as usize as *mut u32, count)
}

/// Ending the call, for this crate's own modules.
pub(crate) unsafe fn abort(reason: u32, descriptor: u32, aux0: u64, aux1: u64) -> ! {
    __souther_abort(reason, descriptor, aux0, aux1)
}

fn align_up(n: usize) -> usize {
    (n + ALIGN - 1) & !(ALIGN - 1)
}

fn memory_bytes() -> usize {
    core::arch::wasm32::memory_size(0) * PAGE
}

/// Whether the `length` bytes from `at` lie in memory: what a run a caller hands in is asked
/// before it is read, since the pointer and the length are the caller's to say. Worked out wider
/// than an address, so that a run ending past the last one is not read as one ending near the
/// first.
pub(crate) fn in_memory(at: u32, length: u32) -> bool {
    at as u64 + length as u64 <= core::arch::wasm32::memory_size(0) as u64 * PAGE as u64
}

/// A panic in this crate ends the call as `BACKEND_INVARIANT_BROKEN`, with the record written, as
/// every other state this crate's code holds cannot happen does: `panic = "abort"` makes a panic
/// end the call rather than unwind, and does not make one impossible — an index past the end of a
/// slice, or an `unwrap` of nothing. Before the record has a place there is nowhere to write it,
/// and the module traps as it is being instantiated.
#[panic_handler]
fn panic(_: &PanicInfo) -> ! {
    unsafe {
        if FAILURE == 0 {
            core::arch::wasm32::unreachable()
        }
        __souther_abort(REASON_BACKEND_INVARIANT_BROKEN, 0, 0, 0)
    }
}
