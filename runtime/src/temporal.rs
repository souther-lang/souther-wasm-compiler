//! A day, a time of day, and the two together.
//!
//! A day is held as how many days it is from the first of January nineteen seventy, and a time of
//! day as how many seconds it is past midnight. Both are one number, so a difference is a
//! subtraction and an ordering is a comparison — and what a day is called in a calendar is worked
//! out from the number where something asks.
//!
//! ```text
//! +0  u32 tag
//! +4  i64 the day, counted from the first of January nineteen seventy
//! +12 i32 the second past midnight
//! ```
//!
//! The day is an `i64` because a `Date` holds the years from -999999999 to 999999999 (spec
//! §temporal-text), some 365 billion days either way, where an `i32` counts some 5.8 million years.
//!
//! A `Date` leaves the second at nothing and a `Time` leaves the day at nothing, so the three are
//! one shape and only what is read off it differs.

use crate::notation;
use crate::{abort, alloc, REASON_REQUIRED_FORM_HAS_NO_PLACE};

const OFF_DAY: usize = 4;
const OFF_SECOND: usize = 12;
const HEADER: u32 = 16;

/// Seconds in a day.
const A_DAY: i64 = 86_400;

/// A day, a time or the two together.
pub unsafe fn made(tag: u32, day: i64, second: i32) -> u32 {
    let cell = alloc(HEADER);
    core::ptr::write_unaligned(cell as usize as *mut u32, tag);
    core::ptr::write_unaligned((cell as usize + OFF_DAY) as *mut i64, day);
    core::ptr::write_unaligned((cell as usize + OFF_SECOND) as *mut i32, second);
    cell
}

/// Which day it is, counted from the first of January nineteen seventy.
pub unsafe fn day(cell: u32) -> i64 {
    core::ptr::read_unaligned((cell as usize + OFF_DAY) as *const i64)
}

/// The first of January of the year zero, counted from the first of January nineteen seventy.
const FIRST_FOUR_DIGIT_DAY: i64 = -719_528;
/// The last of December of the year nine thousand nine hundred and ninety-nine.
const LAST_FOUR_DIGIT_DAY: i64 = 2_932_896;

/// The first year and the last a `Date` and a `DateTime` hold (spec §temporal-text).
const FIRST_YEAR: i64 = -999_999_999;
const LAST_YEAR: i64 = 999_999_999;
/// The first day of the first year and the last of the last, which is what holds a day.
const FIRST_DAY: i128 = day_count(FIRST_YEAR, 1, 1);
const LAST_DAY: i128 = day_count(LAST_YEAR, 12, 31);

/// Whether a day falls in a year written with four digits and no sign.
pub unsafe fn in_four_digit_years(cell: u32) -> bool {
    (FIRST_FOUR_DIGIT_DAY..=LAST_FOUR_DIGIT_DAY).contains(&day(cell))
}

/// How many seconds past midnight.
pub unsafe fn second(cell: u32) -> i32 {
    core::ptr::read_unaligned((cell as usize + OFF_SECOND) as *const i32)
}

/// The year, month and day a count of days falls on.
///
/// Counted from March so that a leap day falls at the end of a year rather than in the middle of
/// one, which is what makes the arithmetic a handful of divisions instead of a table.
pub fn civil(days: i64) -> (i64, u32, u32) {
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let day_of_era = z - era * 146_097;
    let year_of_era =
        (day_of_era - day_of_era / 1460 + day_of_era / 36524 - day_of_era / 146_096) / 365;
    let year = year_of_era + era * 400;
    let day_of_year = day_of_era - (365 * year_of_era + year_of_era / 4 - year_of_era / 100);
    let months = (5 * day_of_year + 2) / 153;
    let day = (day_of_year - (153 * months + 2) / 5 + 1) as u32;
    let month = if months < 10 { months + 3 } else { months - 9 } as u32;
    (if month <= 2 { year + 1 } else { year }, month, day)
}

/// Which day a year, month and day is, counted the same way.
/// Which day a year, month and day is, without saying whether a day can be held there.
///
/// The two questions are asked in two places because the answers belong to two people. Text a
/// caller wrote that names a day this cannot hold is bad input and is refused with the rest; a
/// computation that walks off the end is the model asking for a day there is not, and ends the
/// call. Working the number out is the same either way.
///
/// `i128`, not `i64`: `year` can be a `checked_mul`'d month count divided back down
/// (`moved_by_months`, reached from `Date.addMonths`/`addYears`), so it is not bounded to
/// anything this function chose — and the whole reason to call this is to find out whether the
/// answer reaches a day this holds, which `era * 146_097` cannot answer honestly in `i64` for a
/// `year` large enough to make that product itself leave what an `i64` holds: the release profile
/// has overflow checks off, so it would wrap, silently, and land back inside the days a `Date` holds by
/// coincidence often enough to matter — a decade-scale year read back as a real, wrong day rather
/// than refused. `i128` holds every value the intermediate terms here can reach for any `i64`
/// `year`, so nothing past this point needs to wonder whether it already wrapped.
pub const fn day_count(year: i64, month: u32, day: u32) -> i128 {
    let year = year as i128;
    let y = if month <= 2 { year - 1 } else { year };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let year_of_era = y - era * 400;
    let months = if month > 2 { month - 3 } else { month + 9 } as i128;
    let day_of_year = (153 * months + 2) / 5 + day as i128 - 1;
    let day_of_era = year_of_era * 365 + year_of_era / 4 - year_of_era / 100 + day_of_year;
    era * 146_097 + day_of_era - 719_468
}

/// Whether a day is one a `Date` holds: one in the years the language gives a `Date`, and not
/// whatever fits the number this counts days in.
pub fn holds_a_day(held: i128) -> bool {
    held >= FIRST_DAY && held <= LAST_DAY
}

/// Which day a year, month and day is, ending the call where it is not one a `Date` holds.
pub unsafe fn days(year: i64, month: u32, day: u32) -> i64 {
    let held = day_count(year, month, day);
    if !holds_a_day(held) {
        abort(REASON_REQUIRED_FORM_HAS_NO_PLACE, 0, year as u64, held as u64);
    }
    held as i64
}

/// How many days a month of a year has.
pub fn month_length(year: i64, month: u32) -> u32 {
    match month {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        _ => {
            if (year % 4 == 0 && year % 100 != 0) || year % 400 == 0 {
                29
            } else {
                28
            }
        }
    }
}

/// Whether a year, month and day names a day there is.
pub fn is_a_day(year: i64, month: u32, day: u32) -> bool {
    // And a day a `Date` holds: a year outside the language's is no day of one.
    (1..=12).contains(&month)
        && day >= 1
        && day <= month_length(year, month)
        && holds_a_day(day_count(year, month, day))
}

/// The same day of a later or earlier month, kept inside the month it lands in.
///
/// A month has as many days as it has, so the last of January a month later is the last of
/// February and not the first of March.
pub unsafe fn moved_by_months(days_from_epoch: i64, by: i64) -> i64 {
    let (year, month, day) = civil(days_from_epoch);
    // The same as moving by days: a month count that leaves what a year is held in is a day the
    // calendar does not reach, and the call ends rather than the day wrapping round to another one.
    let months = match (year.checked_mul(12))
        .and_then(|held| held.checked_add(month as i64 - 1))
        .and_then(|held| held.checked_add(by))
    {
        Some(held) => held,
        None => abort(REASON_REQUIRED_FORM_HAS_NO_PLACE, 0, by as u64, year as u64),
    };
    let held_year = months.div_euclid(12);
    let held_month = (months.rem_euclid(12) + 1) as u32;
    let length = month_length(held_year, held_month);
    days(held_year, held_month, if day > length { length } else { day })
}

/// A day as a calendar writes one.
pub unsafe fn written_day(cell: u32) -> (u32, u32) {
    let (year, month, day) = civil(day(cell));
    let out = crate::next_free();
    let mut total = year_written(year);
    total += byte(b'-');
    total += two(month);
    total += byte(b'-');
    total += two(day);
    (out, total)
}

/// A time of day as a clock writes one, leaving the seconds out where there are none.
pub unsafe fn written_time(cell: u32) -> (u32, u32) {
    let held = second(cell);
    let out = crate::next_free();
    let mut total = two((held / 3600) as u32);
    total += byte(b':');
    total += two((held / 60 % 60) as u32);
    if held % 60 != 0 {
        total += byte(b':');
        total += two((held % 60) as u32);
    }
    (out, total)
}

/// A day and a time of day, with the one letter between them that says which is which.
pub unsafe fn written_both(cell: u32) -> (u32, u32) {
    let out = crate::next_free();
    let (_, day_length) = written_day(cell);
    let mut total = day_length;
    total += byte(b'T');
    let (_, time_length) = written_time(cell);
    total += time_length;
    (out, total)
}

unsafe fn year_written(year: i64) -> u32 {
    // Four digits where four are enough, and a sign in front where they are not — which is what a
    // calendar does with a year outside the four it usually writes.
    if (0..=9999).contains(&year) {
        return four(year as u32);
    }
    let mut total = byte(if year < 0 { b'-' } else { b'+' });
    let magnitude = if year < 0 { -year } else { year } as u64;
    let mut room = [0u8; 20];
    let mut places = 0;
    let mut rest = magnitude;
    while rest > 0 {
        room[places] = b'0' + (rest % 10) as u8;
        places += 1;
        rest /= 10;
    }
    while places < 4 {
        room[places] = b'0';
        places += 1;
    }
    for i in (0..places).rev() {
        total += byte(room[i]);
    }
    total
}

unsafe fn four(value: u32) -> u32 {
    let mut total = 0;
    for place in [1000, 100, 10, 1] {
        total += byte(b'0' + (value / place % 10) as u8);
    }
    total
}

unsafe fn two(value: u32) -> u32 {
    byte(b'0' + (value / 10) as u8) + byte(b'0' + (value % 10) as u8)
}

unsafe fn byte(held: u8) -> u32 {
    let at = alloc(1);
    core::ptr::write(at as *mut u8, held);
    1
}

/// Reads a day as a calendar writes one, or answers nothing.
///
/// Which text is a day is the grammar Souther shares with Raoh, and notation-199x reads it. What
/// is asked of the fields, and a day outside the years a `Date` holds is refused here too.
pub unsafe fn read_day(at: u32, length: u32) -> Option<i64> {
    let date = notation199x::read_date(notation::str_at(at, length)).ok()?;
    day_held(date)
}

unsafe fn day_held(date: notation199x::TemporalDate) -> Option<i64> {
    let held = day_count(date.year as i64, date.month as u32, date.day as u32);
    if holds_a_day(held) {
        Some(held as i64)
    } else {
        None
    }
}

/// Reads a time of day as a clock writes one, or answers nothing.
///
/// A `Time` holds no fraction of a second, so one written with a fraction, even a zero one, is
/// refused though the shared grammar admits it (`souther.temporal.TemporalForms`).
pub unsafe fn read_time(at: u32, length: u32) -> Option<i32> {
    let time = notation199x::read_time(notation::str_at(at, length)).ok()?;
    second_of_day(time)
}

fn second_of_day(time: notation199x::TemporalTime) -> Option<i32> {
    if time.nanosecond.is_some() {
        return None;
    }
    Some(time.hour as i32 * 3600 + time.minute as i32 * 60 + time.second as i32)
}

/// Reads a day and a time of day together, or answers nothing.
pub unsafe fn read_both(at: u32, length: u32) -> Option<(i64, i32)> {
    let both = notation199x::read_date_time(notation::str_at(at, length)).ok()?;
    Some((day_held(both.date)?, second_of_day(both.time)?))
}

/// A moment on the timeline: how many seconds it is from the start of nineteen seventy, and how
/// many nanoseconds past that second.
///
/// ```text
/// +0  u32 tag
/// +4  i64 the second, counted from the start of nineteen seventy
/// +12 i32 the nanosecond past it
/// ```
///
/// Wider than a day and a time because it holds what an outside timestamp said, down to the
/// nanosecond. Dropping that would make a value written back out differ from the one that arrived.
pub unsafe fn moment_made(second: i64, nanosecond: i32) -> u32 {
    let cell = alloc(MOMENT_HEADER);
    core::ptr::write_unaligned(cell as usize as *mut u32, crate::value::TAG_INSTANT);
    core::ptr::write_unaligned((cell as usize + OFF_MOMENT) as *mut i64, second);
    core::ptr::write_unaligned((cell as usize + OFF_NANO) as *mut i32, nanosecond);
    cell
}

const OFF_MOMENT: usize = 4;
const OFF_NANO: usize = 12;
const MOMENT_HEADER: u32 = 16;

/// Which second of the timeline a moment is.
pub unsafe fn moment_second(cell: u32) -> i64 {
    core::ptr::read_unaligned((cell as usize + OFF_MOMENT) as *const i64)
}

/// How many nanoseconds past that second.
pub unsafe fn moment_nano(cell: u32) -> i32 {
    core::ptr::read_unaligned((cell as usize + OFF_NANO) as *const i32)
}

/// A moment as a timestamp writes one: the calendar reading it has in no zone but the one it is
/// counted from, and a `Z` saying so.
///
/// The seconds are always there — a clock's own form leaves `:00` out and this one does not, and a
/// moment is not a time of day. A fraction is written to three, six or nine places, whichever is
/// the fewest that says the whole of it: a reading written to a different number of places is a
/// different string for the same moment.
pub unsafe fn written_moment(cell: u32) -> (u32, u32) {
    let held = moment_second(cell);
    let nano = moment_nano(cell);
    // An `Instant` holds a year either side of what a `Date` does, so its day is worked out at the
    // width its second is held in and never made a `Date`'s.
    let days = held.div_euclid(A_DAY);
    let past = held.rem_euclid(A_DAY) as i32;
    let (year, month, day) = civil(days);
    let out = crate::next_free();
    let mut total = year_written(year);
    total += byte(b'-');
    total += two(month);
    total += byte(b'-');
    total += two(day);
    total += byte(b'T');
    total += two((past / 3600) as u32);
    total += byte(b':');
    total += two((past / 60 % 60) as u32);
    total += byte(b':');
    total += two((past % 60) as u32);
    if nano != 0 {
        total += byte(b'.');
        let places = if nano % 1_000_000 == 0 {
            3
        } else if nano % 1_000 == 0 {
            6
        } else {
            9
        };
        let mut divisor = 100_000_000;
        for _ in 0..places {
            total += byte(b'0' + (nano / divisor % 10) as u8);
            divisor /= 10;
        }
    }
    total += byte(b'Z');
    (out, total)
}

/// Reads a moment as a timestamp writes one, or answers nothing.
///
/// An offset is a different spelling of the same moment, and notation-199x reads it as the moment
/// it names. A leap second is not a moment the timeline has, and the grammar refuses it.
pub unsafe fn read_moment(at: u32, length: u32) -> Option<(i64, i32)> {
    let moment = notation199x::read_instant(notation::str_at(at, length)).ok()?;
    Some((moment.epoch_second, moment.nanosecond as i32))
}

/// A day so many days later, or an end to the call where that is not a day a calendar reaches.
///
/// `checked_add` and not a raw `+`: the release profile turns overflow checks off, so a raw `+`
/// would not trap on the way past what an `i64` holds — it would wrap, silently, to whichever
/// value the wraparound happens to land on. Answering off a wrapped `held` is not this function
/// refusing what has no place; it is this function answering a different shift than it was asked
/// to run (issue #23's follow-up: `Date.addYears` and `DateTime.addMinutes`/`addHours` read a
/// `checked_mul`'s own overflow that same unchecked way, before this ever saw the count).
pub unsafe fn moved(days_from_epoch: i64, by: i64) -> i64 {
    match days_from_epoch.checked_add(by) {
        Some(held) if holds_a_day(held as i128) => held,
        Some(held) => {
            abort(REASON_REQUIRED_FORM_HAS_NO_PLACE, 0, held as u64, 0);
        }
        None => abort(REASON_REQUIRED_FORM_HAS_NO_PLACE, 0, by as u64, days_from_epoch as u64),
    }
}

/// The tags a day, a time and the two together are held under, so that what reads one can say
/// which it is looking at.
pub unsafe fn tag_of(cell: u32) -> u32 {
    core::ptr::read_unaligned(cell as usize as *const u32)
}

/// How many seconds a day and a time together is from the start of nineteen seventy.
pub unsafe fn moment(cell: u32) -> i64 {
    day(cell) * A_DAY + second(cell) as i64
}
