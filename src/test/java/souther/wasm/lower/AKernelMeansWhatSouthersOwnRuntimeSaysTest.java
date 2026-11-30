package souther.wasm.lower;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import souther.compiler.abort.AbortKind;
import souther.compiler.core.Kernel;
import souther.compiler.program.CheckedProgram;
import souther.runtime.IntMath;
import souther.runtime.Strings;
import souther.wasm.Compiled;
import souther.wasm.Running;
import souther.wasm.abi.FailureCause;
import souther.wasm.abi.FailureRecord;
import souther.wasm.abi.RuntimeAbi;
import souther.wasm.link.LinkPlan;

/**
 * What an intrinsic means, against Souther's own account of it.
 *
 * <p>These do not say what a kernel should answer. They run the same call twice — once as this
 * backend writes it and once as {@code souther-runtime} runs it, which is what the JVM backend
 * calls — and require the two to agree. A backend that only agreed with its own idea of an
 * operation would agree with nothing.
 */
class AKernelMeansWhatSouthersOwnRuntimeSaysTest {

    private static final String[] TEXTS = {
        "", "a", "abc", "  padded  ", "ごきげんよう", "a😀b", "\tmixed \n", "aaa", "a,b,,c",
        "one\r\ntwo\n", "Ĳ ǅ ß",
        // Non-ASCII members of String whitespace (spec §string-whitespace), and near-miss
        // code points that are not: a run through this must agree byte-for-byte with the same
        // run through souther-runtime, not merely through whichever the WASM backend implements.
        " padded ", "　ごきげんよう　", "a 　b", "\u0085  ",
        "a​b", "a﻿b", "a\u001cb",
        // Each already canonical, and each one that an operation can leave canonical only by
        // composing: turned around, repeated or joined, the combining acute lands after the e.
        "\u0301e", "\u0301", "e", "\u00c5\u0327",
    };

    /**
     * The texts a kernel that also takes a count, a width or a separator is asked of, for each of
     * those: what such a parameter changes is decided by how long a text is, what it holds of the
     * separator, and whether what is put beside it composes, so one text of each is enough. Empty,
     * one and three ASCII characters (three being a width asked), a separator at the start, twice
     * running and next to itself, two and four bytes a code point, and a text whose combining mark
     * composes with what is put before it, and one whose marks are put in canonical order.
     */
    private static final String[] PARAMETERED = {
        "", "a", "aaa", "a,b,,c", "ごきげんよう", "a😀b", "\u0301e", "\u00c5\u0327",
    };

    // Each kernel is asked of every text of a set in one call: the texts go in as one list and the
    // answers come back as one, so a kernel and its parameters cost one call rather than one per
    // text.

    /** {@link #TEXTS} as one JSON list. */
    private static final String ALL = written(List.of(TEXTS));

    /** {@link #PARAMETERED} as one JSON list. */
    private static final String SOME = written(List.of(PARAMETERED));

    @Test
    void measuresAStringWhereSouthersRuntimeMeasuresIt() {
        Running module = compiled("""
                module wording

                behavior sized : (xs: List<String>) -> List<Int>

                let sized (xs) = List.map(s -> String.length(s), xs)
                """);

        assertThat(answerOf(module, "wording.sized", array(ALL)))
                .isEqualTo(value(each(TEXTS, text -> Long.toString(Strings.length(text)))));
    }

    @Test
    void cutsAStringWhereSouthersRuntimeCutsIt() {
        Running module = compiled("""
                module wording

                behavior part : (s: String, from: Int, to: Int) -> String

                let part (s, from, to) = String.slice(from, to, s)
                """);

        // Where a cut can fall tells the paths apart, not how many places there are: at the start,
        // one code point in, one code point short of the end, and at the end, each pair of them in
        // order, so an empty cut, one at either end and one inside are all asked of every text.
        for (String text : TEXTS) {
            long held = Strings.length(text);
            long[] places = java.util.stream.LongStream.of(0, 1, held - 1, held)
                    .filter(at -> at >= 0 && at <= held).distinct().toArray();
            for (long from : places) {
                for (long to : places) {
                    if (to < from) {
                        continue;
                    }
                    assertThat(answerOf(module, "wording.part",
                            array(quoted(text), Long.toString(from), Long.toString(to))))
                            .describedAs(text + " " + from + ".." + to)
                            .isEqualTo(value(quoted(Strings.slice(text, from, to))));
                }
            }
        }
    }

    @Test
    void turnsAStringAroundWhereSouthersRuntimeDoes() {
        Running module = compiled("""
                module wording

                behavior turned : (xs: List<String>) -> List<String>

                let turned (xs) = List.map(s -> String.reverse(s), xs)
                """);

        assertThat(answerOf(module, "wording.turned", array(ALL)))
                .isEqualTo(value(each(TEXTS, text -> quoted(Strings.reverse(text)))));
    }

    @Test
    void repeatsAndTrimsAndJoinsWhereSouthersRuntimeDoes() {
        Running module = compiled("""
                module wording

                behavior many : (n: Int, xs: List<String>) -> List<String>

                let many (n, xs) = List.map(s -> String.repeat(n, s), xs)

                behavior tidied : (xs: List<String>) -> List<String>

                let tidied (xs) = List.map(s -> String.trim(s), xs)

                behavior joined : (sep: String, xs: List<String>) -> String

                let joined (sep, xs) = String.join(sep, xs)
                """);

        for (long times : new long[] {-1, 0, 1, 3}) {
            assertThat(answerOf(module, "wording.many", array(Long.toString(times), SOME)))
                    .describedAs("x" + times)
                    .isEqualTo(value(each(PARAMETERED, text -> quoted(Strings.repeat(text, times)))));
        }
        assertThat(answerOf(module, "wording.tidied", array(ALL)))
                .isEqualTo(value(each(TEXTS, text -> quoted(Strings.trim(text)))));
        assertThat(answerOf(module, "wording.joined",
                array(quoted("-"), "[\"a\",\"b\",\"c\"]")))
                .isEqualTo(value(quoted(Strings.join(List.of("a", "b", "c"), "-"))));
    }

    @Test
    void splitsAndReplacesWhereSouthersRuntimeDoes() {
        Running module = compiled("""
                module wording

                behavior pieces : (sep: String, xs: List<String>) -> List<List<String>>

                let pieces (sep, xs) = List.map(s -> String.split(sep, s), xs)

                behavior swapped : (target: String, put: String, xs: List<String>) -> List<String>

                let swapped (target, put, xs) = List.map(s -> String.replace(target, put, s), xs)
                """);

        for (String separator : new String[] {",", "a", "", "aa"}) {
            assertThat(answerOf(module, "wording.pieces", array(quoted(separator), SOME)))
                    .describedAs("on " + separator)
                    .isEqualTo(value(each(PARAMETERED,
                            text -> written(Strings.split(text, separator)))));
            assertThat(answerOf(module, "wording.swapped",
                    array(quoted(separator), quoted("X"), SOME)))
                    .describedAs(separator + "->X")
                    .isEqualTo(value(each(PARAMETERED,
                            text -> quoted(Strings.replace(text, separator, "X")))));
        }
    }

    @Test
    void breaksAStringIntoCharactersWhereSouthersRuntimeDoes() {
        Running module = compiled("""
                module wording

                behavior letters : (xs: List<String>) -> List<List<String>>

                let letters (xs) = List.map(s -> String.characters(s), xs)

                behavior points : (xs: List<String>) -> List<List<Int>>

                let points (xs) = List.map(s -> String.codePoints(s), xs)
                """);

        assertThat(answerOf(module, "wording.letters", array(ALL)))
                .isEqualTo(value(each(TEXTS, text -> written(Strings.characters(text)))));
        assertThat(answerOf(module, "wording.points", array(ALL)))
                .isEqualTo(value(each(TEXTS, text -> Strings.codePoints(text).toString().replace(" ", ""))));
    }

    @Test
    void recasesAndBreaksAndPadsWhereSouthersRuntimeDoes() {
        Running module = compiled("""
                module wording

                behavior quiet : (xs: List<String>) -> List<String>

                let quiet (xs) = List.map(s -> String.lowercase(s), xs)

                behavior loud : (xs: List<String>) -> List<String>

                let loud (xs) = List.map(s -> String.uppercase(s), xs)

                behavior spoken : (xs: List<String>) -> List<List<String>>

                let spoken (xs) = List.map(s -> String.words(s), xs)

                behavior rows : (xs: List<String>) -> List<List<String>>

                let rows (xs) = List.map(s -> String.lines(s), xs)

                behavior widened : (n: Int, p: String, xs: List<String>) -> List<String>

                let widened (n, p, xs) = List.map(s -> String.padLeft(n, p, s), xs)

                behavior lengthened : (n: Int, p: String, xs: List<String>) -> List<String>

                let lengthened (n, p, xs) = List.map(s -> String.padRight(n, p, s), xs)
                """);

        assertThat(answerOf(module, "wording.quiet", array(ALL)))
                .isEqualTo(value(each(TEXTS, text -> quoted(Strings.lowercase(text)))));
        assertThat(answerOf(module, "wording.loud", array(ALL)))
                .isEqualTo(value(each(TEXTS, text -> quoted(Strings.uppercase(text)))));
        assertThat(answerOf(module, "wording.spoken", array(ALL)))
                .isEqualTo(value(each(TEXTS, text -> written(Strings.words(text)))));
        assertThat(answerOf(module, "wording.rows", array(ALL)))
                .isEqualTo(value(each(TEXTS, text -> written(Strings.lines(text)))));
        for (long width : new long[] {0, 3, 8}) {
            for (String pad : new String[] {"-", "ab", ""}) {
                assertThat(answerOf(module, "wording.widened",
                        array(Long.toString(width), quoted(pad), SOME)))
                        .describedAs("left " + width + " " + pad)
                        .isEqualTo(value(each(PARAMETERED,
                                text -> quoted(Strings.padLeft(text, width, pad)))));
                assertThat(answerOf(module, "wording.lengthened",
                        array(Long.toString(width), quoted(pad), SOME)))
                        .describedAs("right " + width + " " + pad)
                        .isEqualTo(value(each(PARAMETERED,
                                text -> quoted(Strings.padRight(text, width, pad)))));
            }
        }
    }

    /**
     * {@code String.padLeft}/{@code padRight} at the widths most likely to disagree — a hugely
     * negative one included, which {@code Strings.pad}'s own {@code length(s) >= width} answers
     * unchanged on the JVM (trivially true against any negative width) rather than refusing.
     * {@code padding()}'s own {@code missing = wanted - current} could answer that width with a
     * wrapped positive number instead — the release profile has overflow checks off — and read
     * the wrapped value as one to abort over; this is that bug's regression, and, alongside it,
     * the ordinary widths right at the edge of needing to pad at all.
     */
    @Test
    void padsAtTheWidthsMostLikelyToWrap() {
        CheckedProgram program = Compiled.program(List.of("""
                module wording

                behavior widened : (n: Int, p: String, s: String) -> String

                let widened (n, p, s) = String.padLeft(n, p, s)

                behavior lengthened : (n: Int, p: String, s: String) -> String

                let lengthened (n, p, s) = String.padRight(n, p, s)
                """));
        Running module = Running.linked(Compiled.module(program));
        AbortKind expectedLeft = onlyAbortOf(program, Kernel.STRING_PAD_LEFT);
        AbortKind expectedRight = onlyAbortOf(program, Kernel.STRING_PAD_RIGHT);

        for (String text : new String[] {"", "x", "ごきげんよう"}) {
            long current = Strings.codePoints(text).size();
            for (long width : new long[] {
                Long.MIN_VALUE, -1, 0, current, current + 1, Long.MAX_VALUE,
            }) {
                padAgrees(module, "wording.widened", expectedLeft, text, "-", width,
                        () -> Strings.padLeft(text, width, "-"));
                padAgrees(module, "wording.lengthened", expectedRight, text, "-", width,
                        () -> Strings.padRight(text, width, "-"));
            }
        }
    }

    /**
     * Runs {@code export(width, "-", text)} on the compiled module and requires it to agree with
     * {@code jvm} — the same operation {@code souther-runtime}'s own {@code Strings.pad} answers —
     * on all of what "agree" means: raising where and only where the other one does
     * ({@link souther.runtime.ConstraintViolation} against a trap), the trap naming
     * {@code expectedKind} and not some other {@link AbortKind} a Rust call site could have been
     * misread onto (#23's own drift, and the one thing a bare {@code ChicoryException} check
     * cannot tell apart from it), and, where neither raises, the exact same text.
     */
    private static void padAgrees(Running module, String export, AbortKind expectedKind,
            String text, String pad, long width, java.util.function.Supplier<String> jvm) {
        String description = export + "(" + width + ", " + text + ")";
        String arguments = array(Long.toString(width), quoted(pad), quoted(text));
        String expected;
        try {
            expected = jvm.get();
        } catch (souther.runtime.ConstraintViolation _) {
            expected = null;
        }
        if (expected == null) {
            assertThat(causeOf(module, export, arguments))
                    .describedAs(description)
                    .isEqualTo(new FailureCause.Language(expectedKind));
        } else {
            assertThat(answerOf(module, export, arguments))
                    .describedAs(description)
                    .isEqualTo(value(quoted(expected)));
        }
    }

    @Test
    void countsWhereSouthersRuntimeCounts() {
        Running module = compiled("""
                module counting

                behavior compared : (a: Int, b: Int) -> Int

                let compared (a, b) = Int.compare(a, b)

                behavior modulo : (a: Int, b: Int) -> Int

                let modulo (a, b) = Int.floorMod(a, b)

                """);

        // Less, equal and greater, and for the modulus each pairing of signs with a remainder and
        // without one, and a dividend smaller than its divisor: a magnitude repeated with a second
        // sign or a second size asks nothing more.
        long[] numbers = {-7, -1, 0, 3, 7};
        for (long a : numbers) {
            for (long b : numbers) {
                assertThat(answerOf(module, "counting.compared", array(a, b)))
                        .describedAs(a + " " + b)
                        .isEqualTo(value(Long.toString(IntMath.compare(a, b))));
                if (b == 0) {
                    continue;
                }
                assertThat(answerOf(module, "counting.modulo", array(a, b)))
                        .describedAs(a + " mod " + b)
                        .isEqualTo(value(Long.toString(IntMath.floorMod(a, b))));
            }
        }
    }

    /**
     * Every {@code Int} operation this backend writes, against {@code souther-runtime}'s account of
     * it, at the values most likely to disagree — {@code MIN_VALUE}, {@code MAX_VALUE}, and the
     * pairs immediately around a divisor of {@code -1}, where two's-complement arithmetic and
     * checked arithmetic part company. Unlike a regression test written for one known-bad pair, this
     * sweeps every combination the boundary values make, so the next operation that misreads a
     * {@code checked_*}/{@code wrapping_*} choice the way {@code truncatingRemainder} and unary
     * {@code -} once did fails here rather than needing its own pair found by hand first (#23's
     * follow-up: a conformance barrier between {@code AbortSites}/{@code KernelContracts} and this
     * runtime's actual behavior, for the one family — {@code Int} arithmetic — every semantic
     * mismatch found so far but one has come from).
     */
    @Test
    void everyIntOperationAgreesWithSouthersRuntimeAtTheEdgesOfWhatAnIntHolds() {
        CheckedProgram program = Compiled.program(List.of("""
                module edges

                behavior negated : (a: Int) -> Int

                let negated (a) = -a

                behavior remainder : (a: Int, b: Int) -> Int

                let remainder (a, b) = match Int.truncatingRemainder(a, b) with
                    | Int as r -> r
                    | DivisionByZero -> 0

                behavior sum : (a: Int, b: Int) -> Int

                let sum (a, b) = a + b

                behavior difference : (a: Int, b: Int) -> Int

                let difference (a, b) = a - b

                behavior product : (a: Int, b: Int) -> Int

                let product (a, b) = a * b

                behavior halved : (a: Int, b: Int) -> Int

                let halved (a, b) = match Int.truncatingDivide(a, b) with
                    | Int as q -> q
                    | DivisionByZero -> 0
                """));
        Running module = Running.linked(Compiled.module(program));
        AbortKind expectedSum = onlyAbortOf(program, Kernel.INT_ADD);
        AbortKind expectedDifference = onlyAbortOf(program, Kernel.INT_SUBTRACT);
        AbortKind expectedProduct = onlyAbortOf(program, Kernel.INT_MULTIPLY);
        AbortKind expectedHalved = onlyAbortOf(program, Kernel.INT_TRUNCATING_DIVIDE);

        // MIN_VALUE + 1 is the one value -1 takes to the edge without passing it; MAX_VALUE - 1
        // is left out, as MAX_VALUE with 0 already reaches the edge without passing it.
        long[] boundaries = {
            Long.MIN_VALUE, Long.MIN_VALUE + 1, -2, -1, 0, 1, 2, Long.MAX_VALUE,
        };

        for (long a : boundaries) {
            assertThat(answerOf(module, "edges.negated", array(a)))
                    .describedAs("-(" + a + ")")
                    .isEqualTo(value(Long.toString(-a)));

            for (long b : boundaries) {
                agrees(module, "edges.sum", expectedSum, a, b, () -> IntMath.addExact(a, b));
                agrees(module, "edges.difference", expectedDifference, a, b,
                        () -> IntMath.subtractExact(a, b));
                agrees(module, "edges.product", expectedProduct, a, b,
                        () -> IntMath.multiplyExact(a, b));

                if (b == 0) {
                    continue;
                }
                assertThat(answerOf(module, "edges.remainder", array(a, b)))
                        .describedAs(a + " truncatingRemainder " + b)
                        .isEqualTo(value(Long.toString(a % b)));
                agrees(module, "edges.halved", expectedHalved, a, b,
                        () -> IntMath.divideExact(a, b));
            }
        }
    }

    /**
     * Runs {@code export(a, b)} on the compiled module and requires it to agree with {@code jvm} —
     * the overflow-checked {@code IntMath} operation {@code souther-runtime} answers the same
     * behavior with — on all of what "agree" means: raising where and only where the other one does
     * ({@link souther.runtime.ConstraintViolation} against a trap), the trap naming
     * {@code expectedKind} — read off {@code CheckedProgram.kernel(...).aborts()}, never a second
     * hand-kept table of which {@link AbortKind} each operation answers to, so this witnesses that
     * the {@link FailureRecord} agrees with the Program API and not merely with itself — and, where
     * neither raises, the exact same value. Checking only whether something trapped would have
     * missed a wrong answer that happens not to trap as easily as it would have missed a trap that
     * should not have happened, or one that happened for a reason nobody declared.
     */
    private static void agrees(Running module, String export, AbortKind expectedKind, long a,
            long b, java.util.function.LongSupplier jvm) {
        String description = export + "(" + a + ", " + b + ")";
        Long expected;
        try {
            expected = jvm.getAsLong();
        } catch (souther.runtime.ConstraintViolation _) {
            expected = null;
        }
        if (expected == null) {
            assertThat(causeOf(module, export, array(a, b)))
                    .describedAs(description)
                    .isEqualTo(new FailureCause.Language(expectedKind));
        } else {
            assertThat(answerOf(module, export, array(a, b)))
                    .describedAs(description)
                    .isEqualTo(value(Long.toString(expected)));
        }
    }

    /**
     * The one {@link AbortKind} {@code CheckedProgram} declares {@code kernel} can end a call
     * without a value for. Every kernel this file's sweeps use answers exactly one, which is what
     * lets a differential test compare a single expected kind rather than a set.
     */
    private static AbortKind onlyAbortOf(CheckedProgram program, Kernel kernel) {
        var kinds = program.kernel(kernel).aborts().kinds();
        assertThat(kinds).describedAs(kernel.toString()).hasSize(1);
        return kinds.iterator().next();
    }

    /**
     * What the trap {@code export(arguments)} raises names, read off the {@link FailureRecord} the
     * runtime actually wrote rather than assumed from the exception type alone.
     */
    private static FailureCause causeOf(Running module, String export, String arguments) {
        int snapshot = module.call(RuntimeAbi.FAILURE_GENERATION);
        int mark = module.call(RuntimeAbi.ALLOC_MARK);
        try {
            answerOf(module, export, arguments);
            throw new AssertionError(export + " answered " + arguments + " rather than ending");
        } catch (com.dylibso.chicory.wasm.ChicoryException trapped) {
            var record = module.failureRecord();
            module.call(RuntimeAbi.ALLOC_RESET, mark);
            assertThat(record.describesTrapAfter(snapshot)).isTrue();
            return record.cause().orElseThrow();
        }
    }

    @Test
    void walksAListWhereSouthersOwnAccountDoes() {
        Running module = compiled("""
                module counting

                behavior sized : (xs: List<Int>) -> Int

                let sized (xs) = List.length(xs)

                behavior turned : (xs: List<Int>) -> List<Int>

                let turned (xs) = List.reverse(xs)

                behavior total : (xs: List<Int>) -> Int

                let total (xs) = List.sum(xs)

                behavior span : (from: Int, to: Int) -> List<Int>

                let span (from, to) = List.rangeInclusive(from, to)
                """);

        assertThat(answerOf(module, "counting.sized", "[[1,2,3]]")).isEqualTo(value("3"));
        assertThat(answerOf(module, "counting.turned", "[[1,2,3]]")).isEqualTo(value("[3,2,1]"));
        assertThat(answerOf(module, "counting.total", "[[1,2,3]]")).isEqualTo(value("6"));
        assertThat(answerOf(module, "counting.total", "[[]]")).isEqualTo(value("0"));
        assertThat(answerOf(module, "counting.span", "[2,5]")).isEqualTo(value("[2,3,4,5]"));
        assertThat(answerOf(module, "counting.span", "[5,2]")).isEqualTo(value("[]"));
    }

    @Test
    void answersTheCaseAKernelNamesWhereItHasNoValue() {
        Running module = compiled("""
                module counting

                behavior halved : (a: Int, b: Int) -> Int

                let halved (a, b) = match Int.truncatingDivide(a, b) with
                    | Int as q -> q
                    | DivisionByZero -> 0

                behavior read : (s: String) -> Int

                let read (s) = match String.toInt(s) with
                    | Int as n -> n
                    | NotANumber -> -1
                """);

        assertThat(answerOf(module, "counting.halved", "[7,2]")).isEqualTo(value("3"));
        assertThat(answerOf(module, "counting.halved", "[7,0]")).isEqualTo(value("0"));
        for (String text : new String[] {"12", "-12", "+12", "", "x", "1x", "-", "999999999999999999999"}) {
            Object parsed = Strings.toInt(text);
            assertThat(answerOf(module, "counting.read", array(quoted(text))))
                    .describedAs(text)
                    .isEqualTo(value(parsed instanceof Long held ? held.toString() : "-1"));
        }
    }

    @Test
    void writesEveryIntrinsicTheLibraryDeclaresAsSomethingTheRuntimeExports() {
        LinkPlan runtime = LinkPlan.reading(WasmCompiler.runtimeModule());

        for (Kernel kernel : Kernel.values()) {
            String named = WasmCompiler.abiNameOf(kernel);
            assertThat(runtime.layout().export(named))
                    .describedAs(kernel + " is written as " + named)
                    .isPresent();
        }
    }

    /** What {@code answer} writes of each of {@code texts}, as one JSON list. */
    private static String each(String[] texts, java.util.function.Function<String, String> answer) {
        return "[" + String.join(",", java.util.Arrays.stream(texts).map(answer).toList()) + "]";
    }

    private static String value(String written) {
        return "{\"value\":" + written + "}";
    }

    private static String array(String... arguments) {
        return "[" + String.join(",", arguments) + "]";
    }

    private static String array(long a, long b) {
        return "[" + a + "," + b + "]";
    }

    private static String array(long a) {
        return "[" + a + "]";
    }

    /** A string as JSON writes it — matching the control-character escaping
     *  {@code __souther_json_write_string} (runtime/src/json.rs) does, so a text carrying a control
     *  character other than tab/newline/CR still compares equal rather than differing only in how
     *  the two sides spelled the same code point. */
    private static String quoted(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c <= 0x1f) {
                        out.append("\\u").append("%04x".formatted((int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    private static String written(List<String> texts) {
        return "[" + String.join(",", texts.stream().map(
                AKernelMeansWhatSouthersOwnRuntimeSaysTest::quoted).toList()) + "]";
    }

    private static Running compiled(String... sources) {
        return Running.linked(Compiled.module(Compiled.program(List.of(sources))));
    }

    private static String answerOf(Running module, String export, String arguments) {
        int mark = module.call(RuntimeAbi.ALLOC_MARK);
        int address = module.staged(arguments);
        long[] answer = module.callWithString(
                export, address, arguments.getBytes(StandardCharsets.UTF_8).length);
        String written = new String(
                module.read((int) answer[0], (int) answer[1]), StandardCharsets.UTF_8);
        module.call(RuntimeAbi.ALLOC_RESET, mark);
        return written;
    }
}
