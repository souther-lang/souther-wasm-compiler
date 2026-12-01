//! JSON as the neutral source a decoder reads.
//!
//! Parsing and deciding what a value is are two questions, and this file answers only the first.
//! What comes out is the document as it was written — an array is an array, a number is the digits
//! that were there — and which Souther type a given place holds is settled afterwards, by the
//! generated decoder that knows what was declared. That split is the one the JVM backend already
//! makes: a shape is read out of a neutral source, and the source does not know the shape.
//!
//! A number keeps its text. `1` and `1.0` are one amount and two ways of writing it, and which was
//! written decides the scale a `Decimal` reads back with, so the digits are carried rather than a
//! number this file chose to parse them into.
//!
//! # The cell
//!
//! Every parsed value is a cell in the arena:
//!
//! ```text
//! +0  u32 tag
//! +4  u32 length    bytes for a string or a number, entries for an array or an object
//! +8  payload       the bytes, or the entry pointers
//! ```
//!
//! An object's entries are pairs: a key cell and a value cell, in the order the document wrote
//! them. Nothing here sorts them — what a document said is what a decoder is handed.
//!
//! Which bytes are one document, and what each piece of it is, is `souther-json-syntax`'s, which
//! the native runtime reads documents with too: its strings are UTF-8 with no control character
//! written bare, no object of it names a member twice, and one from outside is nested at most
//! `DEEPEST` deep. Text that is not is not one document, and is refused as one, so that every
//! string cell is text and every object's names are its own: a product, a map and a sum each read a
//! member by its name and never have to choose between two. What is here is the cells the events
//! are kept as, and what a document that is not one ends the call as.

use souther_json_syntax::{Event, Malformed};

use crate::{abort, alloc, REASON_MALFORMED_JSON};

/// `null`.
pub const TAG_NULL: u32 = 0;
/// `false`.
pub const TAG_FALSE: u32 = 1;
/// `true`.
pub const TAG_TRUE: u32 = 2;
/// A number, whose payload is the digits as they were written.
pub const TAG_NUMBER: u32 = 3;
/// A string, whose payload is its unescaped UTF-8 bytes.
pub const TAG_STRING: u32 = 4;
/// An array, whose payload is one cell pointer per element.
pub const TAG_ARRAY: u32 = 5;
/// An object, whose payload is a key pointer and a value pointer per entry.
pub const TAG_OBJECT: u32 = 6;
/// An amount a typed caller handed over as text, whose payload is the text. Never parsed: it is
/// what a document a typed value is made into holds where an amount is, so that the reader of an
/// amount says whether the text is one, as the reader of a date says whether text is a date.
pub const TAG_AMOUNT_TEXT: u32 = 7;

const HEADER: usize = 8;

/// Parses a document and answers the cell it is.
///
/// Anything that is not one JSON document ends the call: a decoder reading a half-parsed value
/// would answer about bytes nobody wrote.
#[no_mangle]
pub unsafe extern "C" fn __souther_json_parse(pointer: u32, length: u32) -> u32 {
    read(pointer, length, true, Refusal::Document)
}

/// Parses what a host answered for a behavior it supplies, which the behavior's type is read from.
///
/// Held to what a document from outside is held to, and refused otherwise as the host's answer:
/// text that is not one JSON document is the host breaking its contract and not the caller writing
/// a bad document, so the call ends as an answer outside the behavior's type (see
/// [`crate::value::refuse_answer`]) rather than as `MALFORMED_JSON`.
pub unsafe fn parse_answer(pointer: u32, length: u32, descriptor: u32, behavior: u64) -> u32 {
    read(pointer, length, true, Refusal::Answer { descriptor, behavior })
}

/// Reads back a document this runtime wrote itself, to ask something of what it wrote.
///
/// Not a document from outside, so not held to how deep one from outside may be: whatever the
/// writer writes is read here, however deep, since a value written that deep was walked that deep
/// to write it. What the boundary refuses of a stranger only for its depth it does not refuse of
/// its own writer.
pub unsafe fn parse_own(pointer: u32, length: u32) -> u32 {
    read(pointer, length, false, Refusal::Document)
}

/// What text that is not one document ends the call as, which is a question of who wrote it.
#[derive(Clone, Copy)]
enum Refusal {
    /// What a caller handed in, or this runtime wrote: `MALFORMED_JSON`, where the reading stopped.
    Document,
    /// What a host answered for the behavior whose name is packed in `behavior`, read as the type
    /// `descriptor` names.
    Answer { descriptor: u32, behavior: u64 },
}

/// How far one document from outside may be nested, counting the containers open at once.
///
/// The number the reader both runtimes read documents with holds one to
/// (`souther_json_syntax::DEEPEST`), written here too because a caller handing a document over reads
/// it here, and held to be that number when this is built.
const AS_DEEP_AS: u32 = 200;
const _: () = assert!(AS_DEEP_AS as usize == souther_json_syntax::DEEPEST);

/// Reads the document at `pointer`, held to how deep one from outside may be where `outside` says
/// it came from there.
///
/// A run that does not lie in memory is no document, and is refused before a byte of it is read:
/// the pointer and the length are the caller's, and nothing here reads past what they say.
unsafe fn read(pointer: u32, length: u32, outside: bool, refusal: Refusal) -> u32 {
    if !crate::in_memory(pointer, length) {
        malformed(refusal, pointer, pointer, length);
    }
    let bytes = core::slice::from_raw_parts(pointer as usize as *const u8, length as usize);
    let mut built = Built { innermost: 0, root: 0 };
    let on = |event: Event| built.event(event);
    // `read` holds a document to `DEEPEST`, which is `AS_DEEP_AS`.
    let read = if outside {
        souther_json_syntax::read(bytes, on)
    } else {
        souther_json_syntax::read_at_any_depth(bytes, on)
    };
    if let Err(Malformed { at }) = read {
        malformed(refusal, pointer, pointer + at as u32, length);
    }
    built.root
}

/// Ends the call for a document that stopped being one at `at`, as `refusal` says who wrote it.
unsafe fn malformed(refusal: Refusal, pointer: u32, at: u32, length: u32) -> ! {
    match refusal {
        Refusal::Document => abort(
            REASON_MALFORMED_JSON,
            0,
            at as u64,
            pointer as u64 + length as u64,
        ),
        Refusal::Answer { descriptor, behavior } => {
            crate::value::refuse_unparsed_answer(descriptor, behavior)
        }
    }
}

/// The cells of a document being read, built as its events arrive.
struct Built {
    /// The innermost container open, or nothing at the top.
    innermost: u32,
    /// The cell the whole document is, once it is whole.
    root: u32,
}

/// A container being read, kept in the arena while it is.
///
/// Its entries are held as a list while they are read: how many there are is not known until it
/// closes, and a bump arena cannot leave room for a count it has not got. The container and the
/// nodes are dead as soon as the entries are copied into the cell, and the arena reclaims them when
/// the call that made them ends.
#[repr(C)]
struct Open {
    /// An array's tag or an object's.
    tag: u32,
    /// The first node of the list of cells it holds so far, or nothing.
    first: u32,
    /// The last node of that list.
    last: u32,
    /// How many cells it holds: one per element of an array, a key and a value per member of an
    /// object.
    held: u32,
    /// The container it stands in, or nothing at the top.
    outer: u32,
}

impl Built {
    unsafe fn event(&mut self, event: Event) {
        let value = match event {
            Event::Null => cell(TAG_NULL, 0),
            Event::Bool(false) => cell(TAG_FALSE, 0),
            Event::Bool(true) => cell(TAG_TRUE, 0),
            Event::Number(written) => {
                made_of_bytes(TAG_NUMBER, written.as_ptr() as u32, written.len() as u32)
            }
            Event::String(text) | Event::Key(text) => string(text),
            Event::BeginArray | Event::BeginObject => {
                let open = alloc(core::mem::size_of::<Open>() as u32) as usize as *mut Open;
                let tag = if event == Event::BeginArray { TAG_ARRAY } else { TAG_OBJECT };
                core::ptr::write_unaligned(
                    open,
                    Open { tag, first: 0, last: 0, held: 0, outer: self.innermost },
                );
                self.innermost = open as u32;
                return;
            }
            Event::EndArray | Event::EndObject => {
                let open = core::ptr::read_unaligned(self.innermost as usize as *const Open);
                self.innermost = open.outer;
                // An array's length is its elements, an object's its members; either way the
                // payload is one pointer per cell it holds.
                let entries = if open.tag == TAG_OBJECT { open.held / 2 } else { open.held };
                let out = cell(open.tag, entries);
                let _ = alloc(crate::room(0, open.held, 4));
                let mut node = open.first;
                for i in 0..open.held as usize {
                    write_u32(out as usize + HEADER + 4 * i, read_u32(node as usize));
                    node = read_u32(node as usize + 4);
                }
                out
            }
        };
        if self.innermost == 0 {
            self.root = value;
            return;
        }
        let at = self.innermost as usize as *mut Open;
        let mut open = core::ptr::read_unaligned(at);
        push(&mut open.first, &mut open.last, value);
        open.held += 1;
        core::ptr::write_unaligned(at, open);
    }
}

/// A string cell of the text a string says, its escapes read.
///
/// What an escape stands for is never longer than the escape, so what was written bounds the room
/// the text needs; where nothing was escaped, what was written is the text.
unsafe fn string(text: souther_json_syntax::Text) -> u32 {
    let written = text.written();
    if !text.escaped() {
        return made_of_bytes(TAG_STRING, written.as_ptr() as u32, written.len() as u32);
    }
    let out = cell(TAG_STRING, 0);
    let bytes = alloc(written.len() as u32) as usize;
    let mut length = 0;
    for byte in text.bytes() {
        core::ptr::write((bytes + length) as *mut u8, byte);
        length += 1;
    }
    write_u32(out as usize + 4, length as u32);
    out
}

/// What kind of value a cell is.
#[no_mangle]
pub unsafe extern "C" fn __souther_json_tag(cell: u32) -> u32 {
    read_u32(cell as usize)
}

/// A cell's length: bytes for a string or a number, entries for an array or an object.
#[no_mangle]
pub unsafe extern "C" fn __souther_json_length(cell: u32) -> u32 {
    read_u32(cell as usize + 4)
}

/// Where a string's or a number's bytes start.
#[no_mangle]
pub unsafe extern "C" fn __souther_json_bytes(cell: u32) -> u32 {
    cell + HEADER as u32
}

/// The element at an index of an array.
#[no_mangle]
pub unsafe extern "C" fn __souther_json_element(cell: u32, index: u32) -> u32 {
    read_u32(cell as usize + HEADER + 4 * index as usize)
}

/// The key of an object's entry, which is a string cell.
#[no_mangle]
pub unsafe extern "C" fn __souther_json_key(cell: u32, index: u32) -> u32 {
    read_u32(cell as usize + HEADER + 8 * index as usize)
}

/// The value of an object's entry.
#[no_mangle]
pub unsafe extern "C" fn __souther_json_value(cell: u32, index: u32) -> u32 {
    read_u32(cell as usize + HEADER + 8 * index as usize + 4)
}

/// Puts an object's entries back, `held` key and value pairs from `entries`, in the order given:
/// for a reader that orders them itself, the document having said nothing by its order.
pub unsafe fn put_entries(cell: u32, entries: *const u32, held: u32) {
    core::ptr::copy_nonoverlapping(
        entries as *const u8,
        (cell as usize + HEADER) as *mut u8,
        8 * held as usize,
    );
}

/// A whole number, written as JSON writes one.
///
/// Answers the arena pointer and the length packed low and high, which is how everything that
/// hands text back to a caller answers.
#[no_mangle]
pub unsafe extern "C" fn __souther_json_write_int(value: i64) -> u64 {
    let mut digits = [0u8; 20];
    let written = int_digits(value, &mut digits);
    let out = alloc(written.len() as u32);
    core::ptr::copy_nonoverlapping(written.as_ptr(), out as usize as *mut u8, written.len());
    packed(out, written.len() as u32)
}

/// A number cell of a whole number, its digits written straight into the cell as a parsed one's
/// are: for a document made of a typed value, which is read as the number it holds.
pub(crate) unsafe fn made_of_int(value: i64) -> u32 {
    let mut digits = [0u8; 20];
    let written = int_digits(value, &mut digits);
    made_of_bytes(TAG_NUMBER, written.as_ptr() as u32, written.len() as u32)
}

/// A whole number's digits as JSON writes them, in the room handed over, answering the part of it
/// they fill. The one account of how one is written.
fn int_digits(value: i64, room: &mut [u8; 20]) -> &[u8] {
    // Negated as an i128 so that the most negative i64 has somewhere to go.
    let mut rest = (value as i128).unsigned_abs();
    let mut at = room.len();
    loop {
        at -= 1;
        room[at] = b'0' + (rest % 10) as u8;
        rest /= 10;
        if rest == 0 {
            break;
        }
    }
    if value < 0 {
        at -= 1;
        room[at] = b'-';
    }
    &room[at..]
}

/// `true` or `false`.
#[no_mangle]
pub unsafe extern "C" fn __souther_json_write_bool(value: u32) -> u64 {
    let text: &[u8] = if value != 0 { b"true" } else { b"false" };
    let out = alloc(text.len() as u32) as usize;
    core::ptr::copy_nonoverlapping(text.as_ptr(), out as *mut u8, text.len());
    packed(out as u32, text.len() as u32)
}

/// A string, quoted and escaped.
///
/// What JSON cannot carry as it stands is escaped, and nothing else is: a document that reads back
/// as different text from what went in would make the boundary a place where values change.
#[no_mangle]
pub unsafe extern "C" fn __souther_json_write_string(pointer: u32, length: u32) -> u64 {
    let mut needed = 2;
    for i in 0..length as usize {
        needed += escaped_width(read_u8(pointer as usize + i));
    }
    let out = alloc(needed as u32) as usize;
    let mut at = out;
    write_u8(&mut at, b'"');
    for i in 0..length as usize {
        escape(read_u8(pointer as usize + i), &mut at);
    }
    write_u8(&mut at, b'"');
    packed(out as u32, needed as u32)
}

fn escaped_width(byte: u8) -> usize {
    match byte {
        b'"' | b'\\' | 0x08 | 0x0c | b'\n' | b'\r' | b'\t' => 2,
        0x00..=0x1f => 6,
        _ => 1,
    }
}

unsafe fn escape(byte: u8, at: &mut usize) {
    match byte {
        b'"' => {
            write_u8(at, b'\\');
            write_u8(at, b'"');
        }
        b'\\' => {
            write_u8(at, b'\\');
            write_u8(at, b'\\');
        }
        0x08 => {
            write_u8(at, b'\\');
            write_u8(at, b'b');
        }
        0x0c => {
            write_u8(at, b'\\');
            write_u8(at, b'f');
        }
        b'\n' => {
            write_u8(at, b'\\');
            write_u8(at, b'n');
        }
        b'\r' => {
            write_u8(at, b'\\');
            write_u8(at, b'r');
        }
        b'\t' => {
            write_u8(at, b'\\');
            write_u8(at, b't');
        }
        0x00..=0x1f => {
            write_u8(at, b'\\');
            write_u8(at, b'u');
            write_u8(at, b'0');
            write_u8(at, b'0');
            write_u8(at, hex(byte >> 4));
            write_u8(at, hex(byte & 0x0f));
        }
        other => write_u8(at, other),
    }
}

fn hex(nibble: u8) -> u8 {
    if nibble < 10 {
        b'0' + nibble
    } else {
        b'a' + nibble - 10
    }
}

/// A pointer and a length in one result, low half and high.
pub fn packed(pointer: u32, length: u32) -> u64 {
    (pointer as u64) | ((length as u64) << 32)
}

unsafe fn read_u8(at: usize) -> u8 {
    core::ptr::read(at as *const u8)
}

unsafe fn write_u8(at: &mut usize, byte: u8) {
    core::ptr::write(*at as *mut u8, byte);
    *at += 1;
}

unsafe fn read_u32(at: usize) -> u32 {
    core::ptr::read_unaligned(at as *const u32)
}

unsafe fn write_u32(at: usize, value: u32) {
    core::ptr::write_unaligned(at as *mut u32, value);
}

/// Adds a cell to the end of a list being built in the arena.
unsafe fn push(first: &mut u32, last: &mut u32, value: u32) {
    let node = alloc(8);
    write_u32(node as usize, value);
    write_u32(node as usize + 4, 0);
    if *first == 0 {
        *first = node;
    } else {
        write_u32(*last as usize + 4, node);
    }
    *last = node;
}

/// A cell of a document nobody wrote as text: a typed value, made into the document the JSON
/// boundary would have parsed, so that what reads a document reads it.
///
/// A keyword — `null`, `false`, `true` — carries nothing.
pub(crate) unsafe fn made(tag: u32) -> u32 {
    cell(tag, 0)
}

/// A string or a number of a document nobody wrote as text, its bytes copied after its header as a
/// parsed one's are.
pub(crate) unsafe fn made_of_bytes(tag: u32, at: u32, length: u32) -> u32 {
    let out = cell(tag, length);
    let bytes = alloc(length);
    core::ptr::copy_nonoverlapping(at as usize as *const u8, bytes as usize as *mut u8, length as usize);
    out
}

/// An array or an object of a document nobody wrote as text, with room for `count` elements or
/// entries, each put in afterwards ([`put_element`], [`put_entry`]).
pub(crate) unsafe fn made_holding(tag: u32, count: u32) -> u32 {
    let out = cell(tag, count);
    let _ = alloc(crate::room(0, count, if tag == TAG_OBJECT { 8 } else { 4 }));
    out
}

/// Puts an element into an array [`made_holding`] made.
pub(crate) unsafe fn put_element(array: u32, index: u32, value: u32) {
    write_u32(array as usize + HEADER + 4 * index as usize, value);
}

/// Puts an entry into an object [`made_holding`] made.
pub(crate) unsafe fn put_entry(object: u32, index: u32, key: u32, value: u32) {
    write_u32(object as usize + HEADER + 8 * index as usize, key);
    write_u32(object as usize + HEADER + 8 * index as usize + 4, value);
}

/// Says an object [`made_holding`] made holds fewer entries than it had room for.
pub(crate) unsafe fn holds(object: u32, count: u32) {
    write_u32(object as usize + 4, count);
}

/// Whether text is a number as JSON writes one, which is what a number cell holds and all that
/// what reads one is ready for: the grammar the reader reads a number by, and no other. Text that
/// is one number and nothing else, whitespace included, is read as one event that is all of it.
pub(crate) unsafe fn is_number(at: u32, length: u32) -> bool {
    let text = core::slice::from_raw_parts(at as usize as *const u8, length as usize);
    let mut whole = false;
    let read = souther_json_syntax::read(text, |event| {
        whole = matches!(event, Event::Number(written) if written.len() == text.len());
    });
    read.is_ok() && whole
}

/// A header with room for nothing after it. Whoever wants a payload allocates it next, which the
/// arena puts immediately after — that is the whole of why a bump allocator is what holds these.
unsafe fn cell(tag: u32, length: u32) -> u32 {
    let out = alloc(HEADER as u32);
    write_u32(out as usize, tag);
    write_u32(out as usize + 4, length);
    out
}
