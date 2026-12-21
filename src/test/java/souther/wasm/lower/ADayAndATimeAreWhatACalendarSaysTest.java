package souther.wasm.lower;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dylibso.chicory.wasm.ChicoryException;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import souther.compiler.abort.AbortKind;
import souther.compiler.core.Kernel;
import souther.compiler.program.CheckedProgram;
import souther.wasm.Compiled;
import souther.wasm.Running;
import souther.wasm.abi.FailureCause;
import souther.wasm.abi.FailureRecord;
import souther.wasm.abi.RuntimeAbi;

/**
 * A day, a time of day, and the two together, against what a calendar and a clock say.
 *
 * <p>Neither what a day is called nor what it comes to a month later is this backend's to decide,
 * so the tests run the same question through {@code java.time} — which is what the other backend
 * holds a day as — and require the two to agree.
 */
class ADayAndATimeAreWhatACalendarSaysTest {

    private static final String[] DAYS = {
        "1970-01-01", "2026-09-04", "2024-02-29", "1999-12-31", "2000-03-01", "0001-01-01",
        "2023-01-31", "2023-05-31", "2100-01-31", "1900-01-31",
    };

    private static final String[] TIMES = {"00:00", "09:30", "23:59:59", "12:00:01", "12:34:56"};

    @Test
    void callsADayWhatACalendarCallsIt() {
        Running module = compiled();

        for (String written : DAYS) {
            LocalDate held = LocalDate.parse(written);
            assertThat(answerOf(module, "diary.same", quoted(written)))
                    .describedAs(written)
                    .isEqualTo(value(quoted(held.toString())));
            assertThat(answerOf(module, "diary.year", quoted(written)))
                    .describedAs(written).isEqualTo(value(Integer.toString(held.getYear())));
            assertThat(answerOf(module, "diary.month", quoted(written)))
                    .describedAs(written).isEqualTo(value(Integer.toString(held.getMonthValue())));
            assertThat(answerOf(module, "diary.day", quoted(written)))
                    .describedAs(written).isEqualTo(value(Integer.toString(held.getDayOfMonth())));
        }
    }

    @Test
    void movesADayWhereACalendarMovesIt() {
        Running module = compiled();

        for (String written : DAYS) {
            LocalDate held = LocalDate.parse(written);
            for (long by : new long[] {-400, -31, -1, 0, 1, 31, 400}) {
                assertThat(answerOf(module, "diary.later", quoted(written) + "," + by))
                        .describedAs(written + " + " + by + " days")
                        .isEqualTo(value(quoted(held.plusDays(by).toString())));
                assertThat(answerOf(module, "diary.monthsOn", quoted(written) + "," + by))
                        .describedAs(written + " + " + by + " months")
                        .isEqualTo(value(quoted(held.plusMonths(by).toString())));
                assertThat(answerOf(module, "diary.yearsOn", quoted(written) + "," + by))
                        .describedAs(written + " + " + by + " years")
                        .isEqualTo(value(quoted(held.plusYears(by).toString())));
            }
        }
    }

    @Test
    void countsTheDaysBetweenTwoWhereACalendarCountsThem() {
        Running module = compiled();

        for (String from : DAYS) {
            for (String to : DAYS) {
                long between = ChronoUnit.DAYS.between(LocalDate.parse(from), LocalDate.parse(to));
                assertThat(answerOf(module, "diary.apart", quoted(from) + "," + quoted(to)))
                        .describedAs(from + " to " + to)
                        .isEqualTo(value(Long.toString(between)));
            }
        }
    }

    @Test
    void callsATimeWhatAClockCallsIt() {
        Running module = compiled();

        for (String written : TIMES) {
            LocalTime held = LocalTime.parse(written);
            assertThat(answerOf(module, "diary.sameTime", quoted(written)))
                    .describedAs(written)
                    .isEqualTo(value(quoted(held.toString())));
            assertThat(answerOf(module, "diary.hour", quoted(written)))
                    .describedAs(written).isEqualTo(value(Integer.toString(held.getHour())));
            assertThat(answerOf(module, "diary.minute", quoted(written)))
                    .describedAs(written).isEqualTo(value(Integer.toString(held.getMinute())));
            assertThat(answerOf(module, "diary.second", quoted(written)))
                    .describedAs(written).isEqualTo(value(Integer.toString(held.getSecond())));
        }
    }

    @Test
    void putsADayAndATimeTogetherAndTakesThemApart() {
        Running module = compiled();

        LocalDateTime held = LocalDateTime.of(2026, 9, 4, 9, 30);
        assertThat(answerOf(module, "diary.joined", quoted("2026-09-04") + "," + quoted("09:30")))
                .isEqualTo(value(quoted(held.toString())));
        assertThat(answerOf(module, "diary.dayOf", quoted(held.toString())))
                .isEqualTo(value(quoted(held.toLocalDate().toString())));
        assertThat(answerOf(module, "diary.timeOf", quoted(held.toString())))
                .isEqualTo(value(quoted(held.toLocalTime().toString())));
        assertThat(answerOf(module, "diary.minutesOn", quoted(held.toString()) + ",90"))
                .isEqualTo(value(quoted(held.plusMinutes(90).toString())));
        assertThat(answerOf(module, "diary.hoursOn", quoted(held.toString()) + ",30"))
                .isEqualTo(value(quoted(held.plusHours(30).toString())));
        assertThat(answerOf(module, "diary.hoursOn", quoted(held.toString()) + ",-10"))
                .isEqualTo(value(quoted(held.minusHours(10).toString())));
    }

    @Test
    void answersTheCaseWhereThePartsNameNoDay() {
        Running module = compiled();

        String fallback = "," + quoted("1970-01-01");
        assertThat(answerOf(module, "diary.of", "2023,2,29" + fallback))
                .isEqualTo(value(quoted("1970-01-01")));
        assertThat(answerOf(module, "diary.of", "2024,2,29" + fallback))
                .isEqualTo(value(quoted("2024-02-29")));
        assertThat(answerOf(module, "diary.of", "2024,13,1" + fallback))
                .isEqualTo(value(quoted("1970-01-01")));
    }

    /**
     * A {@code Date} holds the years from -999999999 to 999999999 (spec §temporal-text), which is
     * what {@code java.time} holds too: every one is read, written, taken apart, built and moved
     * as the calendar says, out to the last day either way, and the first day past it is no day.
     */
    @Test
    void holdsEveryYearADateHolds() {
        CheckedProgram program = program();
        Running module = Running.linked(Compiled.module(program));

        String[] far = {"+999999999-12-31", "+10000000-01-01", "-999999999-01-01", "-10000000-01-01"};
        for (String written : far) {
            LocalDate held = LocalDate.parse(written);
            assertThat(answerOf(module, "diary.same", quoted(written)))
                    .describedAs(written).isEqualTo(value(quoted(held.toString())));
            assertThat(answerOf(module, "diary.year", quoted(written)))
                    .describedAs(written).isEqualTo(value(Integer.toString(held.getYear())));
            assertThat(answerOf(module, "diary.of", held.getYear() + "," + held.getMonthValue() + ","
                    + held.getDayOfMonth() + "," + quoted("1970-01-01")))
                    .describedAs(written).isEqualTo(value(quoted(held.toString())));
            for (long by : new long[] {-1, 1, 9_000_000_000L, -9_000_000_000L}) {
                String arguments = quoted(written) + "," + by;
                if (movesWithinTheCalendar(held, by)) {
                    assertThat(answerOf(module, "diary.later", arguments))
                            .describedAs(written + " + " + by + " days")
                            .isEqualTo(value(quoted(held.plusDays(by).toString())));
                } else {
                    assertThat(causeOf(module, "diary.later", arguments))
                            .describedAs(written + " + " + by + " days")
                            .isEqualTo(new FailureCause.Language(onlyAbortOf(program, Kernel.DATE_ADD_DAYS)));
                }
            }
            for (String other : far) {
                assertThat(answerOf(module, "diary.apart", quoted(written) + "," + quoted(other)))
                        .describedAs(written + " to " + other)
                        .isEqualTo(value(Long.toString(ChronoUnit.DAYS.between(held, LocalDate.parse(other)))));
            }
        }

        assertThat(readableByTheJvm("+1000000000-01-01")).isFalse();
        assertThat(answerOf(module, "diary.same", quoted("+1000000000-01-01")))
                .contains("\"code\":\"invalid_format\"");
        assertThat(answerOf(module, "diary.of", "1000000000,1,1," + quoted("1970-01-01")))
                .isEqualTo(value(quoted("1970-01-01")));
    }

    /** Whether {@code java.time} moves {@code held} by {@code by} days to a day it holds. */
    private static boolean movesWithinTheCalendar(LocalDate held, long by) {
        try {
            held.plusDays(by);
            return true;
        } catch (DateTimeException ignored) {
            return false;
        }
    }

    @Test
    void endsTheCallWhereMovingADayLeavesTheCalendar() {
        Running module = compiled();

        // The same answer moving by days already gave. Moving by months and by years reached one
        // by wrapping round, which is a day nobody asked for and nothing marks as wrong.
        for (String[] far : new String[][] {
            {"diary.monthsOn", "90000000000"}, {"diary.yearsOn", "9000000000"},
            {"diary.later", "900000000000"},
        }) {
            assertThatThrownBy(() -> answerOf(module, far[0], quoted("2026-09-04") + "," + far[1]))
                    .describedAs(far[0] + " by " + far[1])
                    .isInstanceOf(ChicoryException.class);
        }
    }

    /**
     * The shift {@code souther-compiler}'s own {@code CalendarArithmeticOffTheEndOfTheRangeAborts
     * Test} runs every temporal shift past — {@code Long.MAX_VALUE} — is not merely far past what
     * a calendar holds; it is far enough that {@code years * 12} or {@code minutes * 60} itself
     * leaves what an {@code Int} holds before this backend ever asks whether the shift does. The
     * release profile has overflow checks off, so a multiplication left unchecked there would
     * wrap — silently, to whichever value the wraparound happens to land on — and this could then
     * answer a day or a moment nobody asked for rather than refuse a shift that has no place; the
     * huge-but-not-{@code Long.MAX_VALUE} shifts above do not exercise that path, because their
     * product still fits an {@code Int} on the way to the day count that actually refuses them.
     * Regression for the fix that read such a wrapped product as the count to shift by.
     */
    @Test
    void endsTheCallWhereTheShiftItselfLeavesWhatAnIntHolds() {
        CheckedProgram program = program();
        Running module = Running.linked(Compiled.module(program));

        for (Object[] far : new Object[][] {
            {"diary.later", "2026-09-04", Kernel.DATE_ADD_DAYS},
            {"diary.monthsOn", "2026-09-04", Kernel.DATE_ADD_MONTHS},
            {"diary.yearsOn", "2026-09-04", Kernel.DATE_ADD_YEARS},
            {"diary.minutesOn", "2026-09-04T09:30", Kernel.DATETIME_ADD_MINUTES},
            {"diary.hoursOn", "2026-09-04T09:30", Kernel.DATETIME_ADD_HOURS},
        }) {
            String export = (String) far[0];
            String subject = (String) far[1];
            AbortKind expected = onlyAbortOf(program, (Kernel) far[2]);
            assertThat(causeOf(module, export, quoted(subject) + "," + Long.MIN_VALUE))
                    .describedAs(export + " by MIN_VALUE")
                    .isEqualTo(new FailureCause.Language(expected));
            assertThat(causeOf(module, export, quoted(subject) + "," + Long.MAX_VALUE))
                    .describedAs(export + " by MAX_VALUE")
                    .isEqualTo(new FailureCause.Language(expected));
        }
    }

    /**
     * The one endpoint {@code MIN_VALUE}/{@code MAX_VALUE} alone cannot stand in for: a shift far
     * enough to overflow {@code day_count}'s own {@code era * 146_097} on the way to the day it
     * names, at a magnitude that lands back inside what a day holds by coincidence rather than
     * refusing outright the way an endpoint shift does. Neither temporal endpoint reaches this —
     * {@code MAX_VALUE} fails {@code checked_mul}/{@code checked_add} before {@code day_count} ever
     * runs, and {@code MIN_VALUE}'s wrap happens to land outside what a day holds anyway — so this
     * is the case a boundary sweep of endpoints by itself would still have missed, and the reason
     * {@code day_count} answers in {@code i128} rather than {@code i64} now.
     */
    @Test
    void endsTheCallWhereTheIntermediateYearItselfOverflowsRatherThanJustTheEndpoints() {
        CheckedProgram program = program();
        Running module = Running.linked(Compiled.module(program));

        for (Object[] far : new Object[][] {
            {"diary.monthsOn", "606065638325558100", Kernel.DATE_ADD_MONTHS},
            {"diary.yearsOn", "50505469860463175", Kernel.DATE_ADD_YEARS},
        }) {
            String export = (String) far[0];
            String by = (String) far[1];
            AbortKind expected = onlyAbortOf(program, (Kernel) far[2]);
            assertThat(causeOf(module, export, quoted("2026-09-04") + "," + by))
                    .describedAs(export + " by " + by)
                    .isEqualTo(new FailureCause.Language(expected));
        }
    }

    /** Whether {@code java.time} reads it, which is what says the day itself is not the problem. */
    private static boolean readableByTheJvm(String written) {
        try {
            LocalDate.parse(written);
            return true;
        } catch (DateTimeException ignored) {
            return false;
        }
    }

    @Test
    void saysSoWhereWhatWasWrittenIsNoDay() {
        Running module = compiled();

        assertThat(answerOf(module, "diary.same", quoted("2026-02-30")))
                .contains("\"code\":\"invalid_format\"");
        assertThat(answerOf(module, "diary.same", quoted("26-01-01")))
                .contains("\"code\":\"invalid_format\"");
        assertThat(answerOf(module, "diary.same", "7")).contains("\"actual\":\"number\"");
    }

    private static String value(String written) {
        return "{\"value\":" + written + "}";
    }

    private static String quoted(String text) {
        return "\"" + text + "\"";
    }

    private static Running compiled() {
        return Running.linked(Compiled.module(program()));
    }

    private static CheckedProgram program() {
        return Compiled.program(List.of("""
                module diary

                behavior same : (d: Date) -> Date

                let same (d) = d

                behavior year : (d: Date) -> Int

                let year (d) = Date.year(d)

                behavior month : (d: Date) -> Int

                let month (d) = Date.month(d)

                behavior day : (d: Date) -> Int

                let day (d) = Date.day(d)

                behavior later : (d: Date, by: Int) -> Date

                let later (d, by) = Date.addDays(by, d)

                behavior monthsOn : (d: Date, by: Int) -> Date

                let monthsOn (d, by) = Date.addMonths(by, d)

                behavior yearsOn : (d: Date, by: Int) -> Date

                let yearsOn (d, by) = Date.addYears(by, d)

                behavior apart : (from: Date, to: Date) -> Int

                let apart (from, to) = Date.daysBetween(from, to)

                behavior sameTime : (t: Time) -> Time

                let sameTime (t) = t

                behavior hour : (t: Time) -> Int

                let hour (t) = Time.hour(t)

                behavior minute : (t: Time) -> Int

                let minute (t) = Time.minute(t)

                behavior second : (t: Time) -> Int

                let second (t) = Time.second(t)

                behavior hoursOn : (dt: DateTime, by: Int) -> DateTime

                let hoursOn (dt, by) = DateTime.addHours(by, dt)

                behavior joined : (d: Date, t: Time) -> DateTime

                let joined (d, t) = DateTime.fromDateAndTime(d, t)

                behavior dayOf : (dt: DateTime) -> Date

                let dayOf (dt) = DateTime.toDate(dt)

                behavior timeOf : (dt: DateTime) -> Time

                let timeOf (dt) = DateTime.toTime(dt)

                behavior minutesOn : (dt: DateTime, by: Int) -> DateTime

                let minutesOn (dt, by) = DateTime.addMinutes(by, dt)

                behavior of : (y: Int, m: Int, d: Int, fallback: Date) -> Date

                let of (y, m, d, fallback) = match Date.fromParts(y, m, d) with
                    | Date as held -> held
                    | NotADate -> fallback
                """));
    }

    private static String answerOf(Running module, String export, String arguments) {
        return module.answerOf(export, "[" + arguments + "]");
    }

    /**
     * The one {@link AbortKind} {@code CheckedProgram} declares {@code kernel} can end a call
     * without a value for. Read off {@code CheckedProgram.kernel(...).aborts()} rather than a
     * second hand-kept table of which kind each temporal shift answers to, so a differential test
     * that checks this witnesses agreement with the Program API and not merely with itself.
     */
    private static AbortKind onlyAbortOf(CheckedProgram program, Kernel kernel) {
        var kinds = program.kernel(kernel).aborts().kinds();
        assertThat(kinds).describedAs(kernel.toString()).hasSize(1);
        return kinds.iterator().next();
    }

    /**
     * What the trap {@code export(arguments)} raises names, read off the {@link FailureRecord} the
     * runtime actually wrote rather than assumed from the exception type alone — the trap could
     * equally be a different {@link AbortKind} a Rust call site was misclassified onto, which a
     * bare {@link ChicoryException} check cannot tell apart from the one expected.
     */
    private static FailureCause causeOf(Running module, String export, String arguments) {
        int snapshot = module.call(RuntimeAbi.FAILURE_GENERATION);
        int mark = module.call(RuntimeAbi.ALLOC_MARK);
        try {
            answerOf(module, export, arguments);
            throw new AssertionError(export + " answered " + arguments + " rather than ending");
        } catch (ChicoryException trapped) {
            var record = module.failureRecord();
            module.call(RuntimeAbi.ALLOC_RESET, mark);
            assertThat(record.describesTrapAfter(snapshot)).isTrue();
            return record.cause().orElseThrow();
        }
    }
}
