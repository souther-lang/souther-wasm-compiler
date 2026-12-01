//! A `String` as the language says what one is, kept as this runtime keeps one.
//!
//! What a string means — the one way text from outside becomes one, its order, its length, and what
//! each operation of the `String` module answers, measured before it is built — is `souther-text`'s,
//! which the native runtime answers with too. What Unicode says of text, and which text is a day
//! or a moment or which strings a pattern accepts, is notation-199x's, which the JVM backend reads
//! in its Java implementation. So no rule of what text is is written here.
//!
//! This module is where a `String` cell becomes the [`Text`] those take, and what they answer
//! becomes a cell again: built text is written where the cell's header put it, and a refusal ends
//! the call.

use heap::string::String;
use souther_text::{AdmissionRefusal, Capacity, Text};

use crate::value::{
    __souther_string, __souther_string_bytes, __souther_string_length, string_adopting,
    string_header,
};
use crate::{abort, REASON_REQUIRED_FORM_HAS_NO_PLACE};

/// The longest text, in code points, a Souther `String` holds (spec §what-a-string-holds): the
/// number `souther_text::LONGEST_TEXT` states, written here as a caller reads it and held to be that
/// number when this is built.
pub const LONGEST_TEXT: usize = (1 << 28) - 1;
const _: () = assert!(LONGEST_TEXT as i64 == souther_text::LONGEST_TEXT);

/// What a `String` holds, as the budget an operation that builds one spends.
pub fn holds() -> Capacity {
    Capacity::of_code_points(souther_text::LONGEST_TEXT)
}

/// The text a `String` cell holds.
///
/// Every `String` was let in by [`admitted`] or built by `souther-text` from ones that were, so its
/// bytes are UTF-8 and are not asked again.
pub unsafe fn str_of(text: u32) -> &'static str {
    str_at(__souther_string_bytes(text), __souther_string_length(text))
}

/// The text a `String` cell holds, as what the language says of text is asked of.
pub unsafe fn held(text: u32) -> Text<'static> {
    Text::held(str_of(text))
}

/// The text at a run of bytes this runtime already holds as UTF-8.
///
/// Not asked again, because every route text comes in by has asked it: a `String` cell was let in
/// by [`admitted`] or built from ones that were, a JSON string cell by the reader, which refuses a
/// document whose strings are not UTF-8 ([`crate::json`]), a typed caller's text by the canonical
/// ABI, whose `string` is UTF-8 on both sides of the lowering, and a pattern's image by the
/// compiler that wrote it.
pub unsafe fn str_at(at: u32, length: u32) -> &'static str {
    core::str::from_utf8_unchecked(core::slice::from_raw_parts(at as *const u8, length as usize))
}

/// A `String` cell holding `text` as it is.
pub unsafe fn made(text: &str) -> u32 {
    __souther_string(text.as_ptr() as u32, text.len() as u32)
}

/// A `String` cell holding a piece of the text `whole` holds: `whole` itself where the piece is all
/// of it, so that nothing is copied for an operation that gave the text back.
pub unsafe fn piece_of(whole: u32, piece: Text) -> u32 {
    if piece.as_str().len() == __souther_string_length(whole) as usize {
        return whole;
    }
    made(piece.as_str())
}

/// A `String` cell of the text `build` built, or an end to the call where it built none: what an
/// operation building text answers nothing for is text no `String` holds, refused before it was
/// made.
///
/// The cell's header is taken before the text is built, so that text built straight after it, as
/// text grown at the top of the arena is, is the cell's bytes and is not copied again
/// ([`string_adopting`]). Whatever `build` reads has to have been made before this is called.
pub unsafe fn built(build: impl FnOnce() -> Option<String>) -> u32 {
    let cell = string_header();
    match build() {
        Some(text) => string_adopting(cell, text),
        None => abort(REASON_REQUIRED_FORM_HAS_NO_PLACE, 0, LONGEST_TEXT as u64, 0),
    }
}

/// Text arriving from outside, as the `String` it is, or nothing where it is not one: its bytes
/// are not UTF-8, or its canonical form is longer than a `String` holds.
///
/// The one way text becomes a value, which is `souther_text::admitted`'s.
pub unsafe fn admitted(at: u32, length: u32) -> Option<u32> {
    let bytes = core::slice::from_raw_parts(at as *const u8, length as usize);
    match souther_text::admitted(bytes, holds()) {
        Ok(text) => Some(made(&text)),
        Err(AdmissionRefusal::NotText | AdmissionRefusal::NoPlace) => None,
    }
}
