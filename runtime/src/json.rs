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
//! A document from outside is held to what a JSON text is: it lies in memory, its strings are
//! UTF-8, and no object of it names a member twice. Text that is not is not one document, and is
//! refused as one, so that every string cell is text and every object's names are its own: a
//! product, a map and a sum each read a member by its name and never have to choose between two.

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
/// Not a document from outside, so not held to how deep one from outside may be, nor asked
/// whether an object names a member twice: whatever the writer writes is read here, however deep,
/// since a value written that deep was walked that deep to write it, and the writer writes each
/// name once. What the boundary refuses of a stranger it does not refuse of its own writer.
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

/// Reads the document at `pointer`, held to what one from outside is held to where `outside` says
/// it came from there.
///
/// A run that does not lie in memory is no document, and is refused before a byte of it is read:
/// the pointer and the length are the caller's, and nothing here reads past what they say.
unsafe fn read(pointer: u32, length: u32, outside: bool, refusal: Refusal) -> u32 {
    let deepest = if outside { AS_DEEP_AS } else { u32::MAX };
    let mut reader = Reader {
        at: pointer as usize,
        end: pointer as usize,
        deepest,
        outside,
        refusal,
    };
    if !crate::in_memory(pointer, length) {
        reader.malformed();
    }
    reader.end = pointer as usize + length as usize;
    let value = reader.value(0);
    reader.spaces();
    if reader.at != reader.end {
        reader.malformed();
    }
    value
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

/// A position in the document, and the readings that move it.
struct Reader {
    at: usize,
    end: usize,
    /// How deep a container it reads, which is the boundary's `AS_DEEP_AS` for a document from
    /// outside and no bound for one this runtime wrote itself.
    deepest: u32,
    /// Whether the document is from outside, and so held to naming each member of an object once.
    outside: bool,
    /// What the document not being one ends the call as.
    refusal: Refusal,
}

/// How far one document may be nested.
///
/// A walk into an array or an object is a call, and a machine's stack is not something a caller
/// may write down how much of. Past this the document is refused the way anything that is not one
/// document is refused — with what a caller can read — rather than by the stack running out, which
/// is a fault of this module and reads as one.
///
/// How deep a value stands is handed to the walk that reads it, one more than its container's,
/// rather than counted up and down beside the walk: it is then the depth of the call that reads
/// it, and leaving a container cannot fail to give back what entering it took. Counted beside the
/// walk, it was never given back, and a document holding two hundred containers side by side was
/// refused as though they were nested.
const AS_DEEP_AS: u32 = 200;

impl Reader {
    /// A value standing `depth` containers in.
    unsafe fn value(&mut self, depth: u32) -> u32 {
        self.spaces();
        match self.peek() {
            b'n' => self.keyword(b"null", TAG_NULL),
            b't' => self.keyword(b"true", TAG_TRUE),
            b'f' => self.keyword(b"false", TAG_FALSE),
            b'"' => self.string(),
            b'[' => self.array(depth + 1),
            b'{' => self.object(depth + 1),
            b'-' | b'0'..=b'9' => self.number(),
            _ => self.malformed(),
        }
    }

    unsafe fn keyword(&mut self, word: &[u8], tag: u32) -> u32 {
        if self.end - self.at < word.len() {
            self.malformed();
        }
        for (i, expected) in word.iter().enumerate() {
            if read_u8(self.at + i) != *expected {
                self.malformed();
            }
        }
        self.at += word.len();
        cell(tag, 0)
    }

    unsafe fn number(&mut self) -> u32 {
        let start = self.at;
        match number_end(start, self.end) {
            Ok(past) => self.at = past,
            Err(stopped) => {
                self.at = stopped;
                self.malformed();
            }
        }
        let length = self.at - start;
        let out = cell(TAG_NUMBER, length as u32);
        let _ = alloc(length as u32);
        core::ptr::copy_nonoverlapping(start as *const u8, (out as usize + HEADER) as *mut u8, length);
        out
    }

    unsafe fn string(&mut self) -> u32 {
        self.expect(b'"');
        // Unescaping only shortens, so the escaped span bounds what the unescaped bytes need. The
        // span is this string's and not the rest of the document's: a document of many strings
        // would otherwise take room for the rest of itself once per string.
        let room = self.escaped_span();
        // A JSON text is UTF-8, so bytes that are not are no document. Asked of the span as it was
        // written: an escape is ASCII, so a character an escape interrupts is not UTF-8 there
        // either, and what an escape stands for is written as UTF-8 below.
        if let Err(broken) =
            core::str::from_utf8(core::slice::from_raw_parts(self.at as *const u8, room))
        {
            self.at += broken.valid_up_to();
            self.malformed();
        }
        let out = cell(TAG_STRING, 0);
        let _ = alloc(room as u32);
        let mut written = 0usize;
        let bytes = out as usize + HEADER;
        loop {
            if self.at >= self.end {
                self.malformed();
            }
            let byte = read_u8(self.at);
            self.at += 1;
            match byte {
                b'"' => break,
                b'\\' => written += self.escapee(bytes + written),
                other => {
                    core::ptr::write((bytes + written) as *mut u8, other);
                    written += 1;
                }
            }
        }
        write_u32(out as usize + 4, written as u32);
        out
    }

    /// How many bytes from here to the quote that closes the string, which a backslash in front of
    /// does not. A string that never closes is not read, so a document without the quote is
    /// malformed here.
    unsafe fn escaped_span(&self) -> usize {
        let mut at = self.at;
        while at < self.end {
            match read_u8(at) {
                b'"' => return at - self.at,
                b'\\' => at += 2,
                _ => at += 1,
            }
        }
        self.malformed()
    }

    /// Writes what one backslash escape stands for, and answers how many bytes that took.
    unsafe fn escapee(&mut self, out: usize) -> usize {
        if self.at >= self.end {
            self.malformed();
        }
        let byte = read_u8(self.at);
        self.at += 1;
        let plain = match byte {
            b'"' => b'"',
            b'\\' => b'\\',
            b'/' => b'/',
            b'b' => 0x08,
            b'f' => 0x0c,
            b'n' => b'\n',
            b'r' => b'\r',
            b't' => b'\t',
            b'u' => return self.codepoint(out),
            _ => self.malformed(),
        };
        core::ptr::write(out as *mut u8, plain);
        1
    }

    /// Writes what a `\u` escape stands for as UTF-8, joining a surrogate pair into the one
    /// character it is written as two halves of.
    unsafe fn codepoint(&mut self, out: usize) -> usize {
        let mut point = self.four_hex() as u32;
        if (0xd800..0xdc00).contains(&point) {
            if self.end - self.at < 2 || read_u8(self.at) != b'\\' || read_u8(self.at + 1) != b'u' {
                self.malformed();
            }
            self.at += 2;
            let low = self.four_hex() as u32;
            if !(0xdc00..0xe000).contains(&low) {
                self.malformed();
            }
            point = 0x10000 + ((point - 0xd800) << 10) + (low - 0xdc00);
        } else if (0xdc00..0xe000).contains(&point) {
            self.malformed();
        }
        let mut at = out;
        if point < 0x80 {
            write_u8(&mut at, point as u8);
        } else if point < 0x800 {
            write_u8(&mut at, 0xc0 | (point >> 6) as u8);
            write_u8(&mut at, 0x80 | (point & 0x3f) as u8);
        } else if point < 0x10000 {
            write_u8(&mut at, 0xe0 | (point >> 12) as u8);
            write_u8(&mut at, 0x80 | ((point >> 6) & 0x3f) as u8);
            write_u8(&mut at, 0x80 | (point & 0x3f) as u8);
        } else {
            write_u8(&mut at, 0xf0 | (point >> 18) as u8);
            write_u8(&mut at, 0x80 | ((point >> 12) & 0x3f) as u8);
            write_u8(&mut at, 0x80 | ((point >> 6) & 0x3f) as u8);
            write_u8(&mut at, 0x80 | (point & 0x3f) as u8);
        }
        at - out
    }

    unsafe fn four_hex(&mut self) -> u16 {
        if self.end - self.at < 4 {
            self.malformed();
        }
        let mut value = 0u16;
        for _ in 0..4 {
            let digit = match read_u8(self.at) {
                d @ b'0'..=b'9' => d - b'0',
                d @ b'a'..=b'f' => d - b'a' + 10,
                d @ b'A'..=b'F' => d - b'A' + 10,
                _ => self.malformed(),
            };
            value = (value << 4) | digit as u16;
            self.at += 1;
        }
        value
    }

    /// An array that is the `depth`th container in.
    unsafe fn array(&mut self, depth: u32) -> u32 {
        if depth > self.deepest {
            self.malformed();
        }
        self.expect(b'[');
        self.spaces();
        let mut first = 0u32;
        let mut last = 0u32;
        let mut count = 0u32;
        if self.peek() != b']' {
            loop {
                let value = self.value(depth);
                push(&mut first, &mut last, value);
                count += 1;
                self.spaces();
                match self.peek() {
                    b',' => self.at += 1,
                    b']' => break,
                    _ => self.malformed(),
                }
            }
        }
        self.expect(b']');
        let out = cell(TAG_ARRAY, count);
        let _ = alloc(crate::room(0, count, 4));
        let mut node = first;
        for i in 0..count as usize {
            write_u32(out as usize + HEADER + 4 * i, read_u32(node as usize));
            node = read_u32(node as usize + 4);
        }
        out
    }

    /// An object that is the `depth`th container in.
    unsafe fn object(&mut self, depth: u32) -> u32 {
        if depth > self.deepest {
            self.malformed();
        }
        self.expect(b'{');
        self.spaces();
        let mut first = 0u32;
        let mut last = 0u32;
        let mut count = 0u32;
        if self.peek() != b'}' {
            loop {
                self.spaces();
                if self.peek() != b'"' {
                    self.malformed();
                }
                let key = self.string();
                self.spaces();
                self.expect(b':');
                let value = self.value(depth);
                push(&mut first, &mut last, key);
                push(&mut first, &mut last, value);
                count += 1;
                self.spaces();
                match self.peek() {
                    b',' => self.at += 1,
                    b'}' => break,
                    _ => self.malformed(),
                }
            }
        }
        self.expect(b'}');
        let out = cell(TAG_OBJECT, count);
        let _ = alloc(crate::room(0, count, 8));
        let mut node = first;
        for i in 0..2 * count as usize {
            write_u32(out as usize + HEADER + 4 * i, read_u32(node as usize));
            node = read_u32(node as usize + 4);
        }
        if self.outside && !names_each_member_once(out, count) {
            self.malformed();
        }
        out
    }

    unsafe fn spaces(&mut self) {
        while self.at < self.end {
            match read_u8(self.at) {
                b' ' | b'\t' | b'\n' | b'\r' => self.at += 1,
                _ => return,
            }
        }
    }

    unsafe fn peek(&mut self) -> u8 {
        if self.at >= self.end {
            self.malformed();
        }
        read_u8(self.at)
    }

    unsafe fn expect(&mut self, byte: u8) {
        if self.peek() != byte {
            self.malformed();
        }
        self.at += 1;
    }

    unsafe fn malformed(&self) -> ! {
        match self.refusal {
            Refusal::Document => abort(REASON_MALFORMED_JSON, 0, self.at as u64, self.end as u64),
            Refusal::Answer { descriptor, behavior } => {
                crate::value::refuse_unparsed_answer(descriptor, behavior)
            }
        }
    }
}

/// Whether no two of an object's `count` member names are the same text.
///
/// The names sorted, so that two that are the same stand next to each other: an object is as long
/// as whoever sent it wanted, and comparing each name with every other costs the square of that.
/// Merged in runs that double, which is all the sort this asks for and less code in every module
/// than the library's.
unsafe fn names_each_member_once(object: u32, count: u32) -> bool {
    if count < 2 {
        return true;
    }
    let count = count as usize;
    let mut names = crate::alloc_words(count);
    let mut room = crate::alloc_words(count);
    for (i, name) in names.iter_mut().enumerate() {
        *name = __souther_json_key(object, i as u32);
    }
    let mut width = 1;
    while width < count {
        let mut at = 0;
        while at < count {
            let middle = count.min(at + width);
            let end = count.min(at + 2 * width);
            let (mut left, mut right) = (at, middle);
            for slot in room.iter_mut().take(end).skip(at) {
                if left < middle && (right == end || text_of(names[left]) <= text_of(names[right]))
                {
                    *slot = names[left];
                    left += 1;
                } else {
                    *slot = names[right];
                    right += 1;
                }
            }
            at += 2 * width;
        }
        core::mem::swap(&mut names, &mut room);
        width *= 2;
    }
    names
        .windows(2)
        .all(|pair| text_of(pair[0]) != text_of(pair[1]))
}

/// The bytes a string cell holds.
unsafe fn text_of(cell: u32) -> &'static [u8] {
    core::slice::from_raw_parts(
        (cell as usize + HEADER) as *const u8,
        read_u32(cell as usize + 4) as usize,
    )
}

/// Adds a cell to the end of a list being built in the arena.
///
/// A container's elements are held this way while they are read: how many there are is not known
/// until the closing bracket, and a bump arena cannot leave room for a count it has not got. The
/// nodes are dead as soon as the entries are copied into the cell, and the arena reclaims them
/// when the call that made them ends.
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
/// what reads one is ready for: the grammar the parser reads a number by, and no other.
pub(crate) unsafe fn is_number(at: u32, length: u32) -> bool {
    let end = (at + length) as usize;
    number_end(at as usize, end) == Ok(end)
}

/// Where a number written from `at` on ends, as JSON writes one, or where it stopped being one.
///
/// The one account of the grammar. A leading zero is not a way of writing a longer number, so
/// `01` ends after the `0`: as a document it is two tokens rather than one value, and as an amount
/// it is text that is no amount.
unsafe fn number_end(at: usize, end: usize) -> Result<usize, usize> {
    let digits = |from: usize| -> Result<usize, usize> {
        let mut i = from;
        while i < end && read_u8(i).is_ascii_digit() {
            i += 1;
        }
        if i == from { Err(from) } else { Ok(i) }
    };
    let mut i = at;
    if i < end && read_u8(i) == b'-' {
        i += 1;
    }
    if i < end && read_u8(i) == b'0' {
        i += 1;
    } else {
        i = digits(i)?;
    }
    if i < end && read_u8(i) == b'.' {
        i = digits(i + 1)?;
    }
    if i < end && (read_u8(i) | 0x20) == b'e' {
        i += 1;
        if i < end && (read_u8(i) == b'+' || read_u8(i) == b'-') {
            i += 1;
        }
        i = digits(i)?;
    }
    Ok(i)
}

/// A header with room for nothing after it. Whoever wants a payload allocates it next, which the
/// arena puts immediately after — that is the whole of why a bump allocator is what holds these.
unsafe fn cell(tag: u32, length: u32) -> u32 {
    let out = alloc(HEADER as u32);
    write_u32(out as usize, tag);
    write_u32(out as usize + 4, length);
    out
}
