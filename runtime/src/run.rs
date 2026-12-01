//! A run of bytes in this module's memory, as Rust may hold it.
//!
//! An address and a length are two numbers to WebAssembly and to whoever calls this module, and
//! any two that stay below the end of memory name bytes it may read, address 0 among them. A
//! slice in Rust is held to more: it does not start at address 0, even when it is empty, and it is
//! no longer than an `isize` counts. So a run that lies in memory may still be no slice, and
//! making one of it anyway is undefined behaviour however the bytes then read.
//!
//! This is the one place a slice is made of an address and a length, so that what Rust asks of one
//! is asked once, and not by each reader of a run from what it remembered to ask.
//! `ARunIsMadeASliceInOnePlaceTest` holds every other file of the runtime to that. A run is made
//! one of two ways, by who answers for it:
//!
//! - [`handed`]: a caller's, which may be anything, and is refused where it is no slice.
//! - [`held`]: this runtime's own — a cell's bytes, a value's text, data the compiler wrote, or
//!   what generated code hands an export with — which is a slice by how it was made, and is asked
//!   only what that does not settle.

/// Why a run a caller handed over is no slice.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) enum NoSlice {
    /// It does not lie in memory, or is longer than an `isize` counts: more than this memory, or
    /// Rust, has room for.
    PastRoom,
    /// It starts at address 0, which lies in memory and starts no slice.
    AtZero,
}

/// The `length` bytes from `at`, where a caller handed them over, or why they are not a slice Rust
/// may hold. An empty run is the empty slice wherever it says it starts. What a refusal ends the
/// call as is the caller's door's to say.
pub(crate) unsafe fn handed(at: u32, length: u32) -> Result<&'static [u8], NoSlice> {
    if length == 0 {
        return Ok(&[]);
    }
    let in_memory = at as u64 + length as u64
        <= core::arch::wasm32::memory_size(0) as u64 * crate::PAGE as u64;
    if length as u64 > isize::MAX as u64 || !in_memory {
        return Err(NoSlice::PastRoom);
    }
    if at == 0 {
        return Err(NoSlice::AtZero);
    }
    Ok(core::slice::from_raw_parts(at as usize as *const u8, length as usize))
}

/// The `length` bytes from `at`, where this runtime made them.
///
/// Of what Rust asks of a slice, only that an empty one starts somewhere is asked here: a run of
/// this runtime's own that is empty may be said to start at 0, as a literal the compiler wrote
/// empty may. The rest holds of every such run by how it was made, and is not asked again on every
/// string compared or read. One that is not empty does not start at 0: the arena starts past the
/// failure record and the static data, and the static data where the linker puts it, at 1024. And
/// none is longer than an `isize` counts: a string is at most 2^30 bytes, and every other run this
/// runtime holds is a cell of a value it built or a piece of a document a caller handed over, which
/// [`handed`] held to that.
#[inline]
pub(crate) unsafe fn held(at: u32, length: u32) -> &'static [u8] {
    if length == 0 {
        return &[];
    }
    core::slice::from_raw_parts(at as usize as *const u8, length as usize)
}

/// The text at a run this runtime made and holds as UTF-8, which is not asked again: every route
/// text comes in by has asked it ([`crate::notation::str_at`]).
#[inline]
pub(crate) unsafe fn held_text(at: u32, length: u32) -> &'static str {
    core::str::from_utf8_unchecked(held(at, length))
}

/// `count` words from the arena, as a slice: a slice of `u32` has to begin at a multiple of four,
/// which [`crate::alloc`] does not, so they are taken from [`crate::alloc_aligned`], which pads
/// first and never answers address 0.
pub(crate) unsafe fn words(count: usize) -> &'static mut [u32] {
    let bytes = crate::room(0, u32::try_from(count).unwrap_or(u32::MAX), 4);
    core::slice::from_raw_parts_mut(crate::alloc_aligned(bytes, 4) as usize as *mut u32, count)
}
