package souther.wasm.abi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dylibso.chicory.wasm.ChicoryException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import souther.wasm.Running;

/**
 * The runtime's JSON reading, run against documents.
 *
 * <p>What is checked is that a document comes back as it was written. Which Souther type reads a
 * given place is a later question and is not asked here — a number is the digits that were there,
 * and nothing has yet decided whether they are an {@code Int} or a {@code Decimal}.
 */
class TheRuntimeReadsJsonAsTheDocumentWroteItTest {

    @Test
    void readsEachKindAsTheKindItIs() {
        Running runtime = Running.bareRuntime();

        assertThat(tagOf(runtime, "null")).isEqualTo(JsonTag.NULL);
        assertThat(tagOf(runtime, "true")).isEqualTo(JsonTag.TRUE);
        assertThat(tagOf(runtime, "false")).isEqualTo(JsonTag.FALSE);
        assertThat(tagOf(runtime, "42")).isEqualTo(JsonTag.NUMBER);
        assertThat(tagOf(runtime, "\"x\"")).isEqualTo(JsonTag.STRING);
        assertThat(tagOf(runtime, "[]")).isEqualTo(JsonTag.ARRAY);
        assertThat(tagOf(runtime, "{}")).isEqualTo(JsonTag.OBJECT);
    }

    @Test
    void keepsANumbersDigitsRatherThanANumberItParsedThemInto() {
        Running runtime = Running.bareRuntime();

        assertThat(textAt(runtime, parsed(runtime, "1"))).isEqualTo("1");
        assertThat(textAt(runtime, parsed(runtime, "1.0"))).isEqualTo("1.0");
        assertThat(textAt(runtime, parsed(runtime, "-2.5e-3"))).isEqualTo("-2.5e-3");
    }

    @Test
    void readsAStringBackAsTheTextItStandsFor() {
        Running runtime = Running.bareRuntime();

        assertThat(textAt(runtime, parsed(runtime, "\"a\\\"b\\\\c\\nd\\te\"")))
                .isEqualTo("a\"b\\c\nd\te");
        assertThat(textAt(runtime, parsed(runtime, "\"\\u3042\""))).isEqualTo("あ");
        assertThat(textAt(runtime, parsed(runtime, "\"\\ud83d\\ude00\""))).isEqualTo("😀");
        assertThat(textAt(runtime, parsed(runtime, "\"ごきげんよう\""))).isEqualTo("ごきげんよう");
    }

    @Test
    void takesRoomForAStringByWhatTheStringIsAndNotByTheRestOfTheDocument() {
        Running runtime = Running.bareRuntime();
        StringBuilder written = new StringBuilder("[");
        for (int i = 0; i < 4000; i++) {
            written.append(i == 0 ? "" : ",").append("\"item-").append(i).append('"');
        }
        String document = written.append(']').toString();
        int length = document.getBytes(StandardCharsets.UTF_8).length;

        int before = runtime.call(RuntimeAbi.ALLOC_MARK);
        int array = parsed(runtime, document);
        int taken = runtime.call(RuntimeAbi.ALLOC_MARK) - before;

        assertThat(runtime.call(RuntimeAbi.JSON_LENGTH, array)).isEqualTo(4000);
        // The document, and a cell and the bytes of each string: a few times its length, where
        // room for the rest of the document per string was several thousand times it.
        assertThat(taken).isLessThan(16 * length);
    }

    @Test
    void keepsAnArraysElementsInTheOrderTheyWereWritten() {
        Running runtime = Running.bareRuntime();
        int array = parsed(runtime, "[1, \"two\", true]");

        assertThat(runtime.call(RuntimeAbi.JSON_LENGTH, array)).isEqualTo(3);
        assertThat(textAt(runtime, element(runtime, array, 0))).isEqualTo("1");
        assertThat(textAt(runtime, element(runtime, array, 1))).isEqualTo("two");
        assertThat(runtime.call(RuntimeAbi.JSON_TAG, element(runtime, array, 2)))
                .isEqualTo(JsonTag.TRUE.tag());
    }

    @Test
    void keepsAnObjectsEntriesInTheOrderTheyWereWritten() {
        Running runtime = Running.bareRuntime();
        int object = parsed(runtime, "{\"b\": 2, \"a\": 1}");

        assertThat(runtime.call(RuntimeAbi.JSON_LENGTH, object)).isEqualTo(2);
        assertThat(textAt(runtime, runtime.call(RuntimeAbi.JSON_KEY, object, 0))).isEqualTo("b");
        assertThat(textAt(runtime, runtime.call(RuntimeAbi.JSON_VALUE, object, 0))).isEqualTo("2");
        assertThat(textAt(runtime, runtime.call(RuntimeAbi.JSON_KEY, object, 1))).isEqualTo("a");
    }

    @Test
    void readsWhatIsNestedInsideAContainer() {
        Running runtime = Running.bareRuntime();
        int outer = parsed(runtime, "{\"xs\": [{\"n\": 7}]}");
        int list = runtime.call(RuntimeAbi.JSON_VALUE, outer, 0);
        int first = element(runtime, list, 0);

        assertThat(textAt(runtime, runtime.call(RuntimeAbi.JSON_KEY, first, 0))).isEqualTo("n");
        assertThat(textAt(runtime, runtime.call(RuntimeAbi.JSON_VALUE, first, 0))).isEqualTo("7");
    }

    @Test
    void endsTheCallOnWhatIsNotOneDocument() {
        for (String written : new String[] {
                "", "[1,", "{\"a\"}", "tru", "01", "\"unterminated", "1 2", "[1]]", "\"\\q\"",
                "+1", ".5", "1.", "-", "[,]", "{1:2}",
        }) {
            Running runtime = Running.bareRuntime();
            int snapshot = runtime.call(RuntimeAbi.FAILURE_GENERATION);
            int address = runtime.staged(written);

            assertThatThrownBy(() -> runtime.call(RuntimeAbi.JSON_PARSE, address,
                    written.getBytes(StandardCharsets.UTF_8).length))
                    .describedAs(written)
                    .isInstanceOf(ChicoryException.class);

            FailureRecord record = runtime.failureRecord();
            assertThat(record.describesTrapAfter(snapshot)).describedAs(written).isTrue();
            assertThat(record.cause()).describedAs(written).contains(new FailureCause.Wasm(WasmFault.MALFORMED_JSON));
        }
    }

    @Test
    void endsTheCallOnTextThatIsNoJsonTextHoweverWellItParses() {
        // What a host other than the glue may hand over: bytes that are not UTF-8, among them a
        // character an escape interrupts, a control character written bare in a string, and an
        // object naming one member twice, spelled alike or once through an escape.
        for (byte[] written : new byte[][] {
                {'"', (byte) 0xff, '"'},
                {'"', (byte) 0xc3, '\\', 'u', '0', '0', '4', '1', '"'},
                {'"', 'a', '\n', 'b', '"'},
                "{\"a\":1,\"b\":2,\"a\":3}".getBytes(StandardCharsets.UTF_8),
                "{\"a\":1,\"\\u0061\":2}".getBytes(StandardCharsets.UTF_8),
        }) {
            Running runtime = Running.bareRuntime();
            int address = runtime.call(RuntimeAbi.ALLOC, written.length);
            runtime.write(address, written);

            assertThat(endedAs(runtime, address, written.length))
                    .describedAs(new String(written, StandardCharsets.ISO_8859_1))
                    .contains(new FailureCause.Wasm(WasmFault.MALFORMED_JSON));
        }
    }

    @Test
    void endsTheCallOnARunThatDoesNotLieInMemoryBeforeReadingAByteOfIt() {
        Running runtime = Running.bareRuntime();
        int top = runtime.memoryBytes();

        assertThat(endedAs(runtime, top - 1, 2)).contains(new FailureCause.Wasm(WasmFault.MALFORMED_JSON));
        // Address 0 lies in memory to WebAssembly, and starts no slice Rust may hold: refused, and
        // an empty run there is the empty document, which is none.
        assertThat(endedAs(Running.bareRuntime(), 0, 1))
                .contains(new FailureCause.Wasm(WasmFault.MALFORMED_JSON));
        assertThat(endedAs(Running.bareRuntime(), 0, 0))
                .contains(new FailureCause.Wasm(WasmFault.MALFORMED_JSON));
        // A run whose end wraps round past the last address to a small one.
        assertThat(endedAs(Running.bareRuntime(), -16, 32))
                .contains(new FailureCause.Wasm(WasmFault.MALFORMED_JSON));
    }

    /** Why the call parsing what is at {@code address} ended, which it is held to have done. */
    private static Optional<FailureCause> endedAs(Running runtime, int address, int length) {
        int snapshot = runtime.call(RuntimeAbi.FAILURE_GENERATION);
        assertThatThrownBy(() -> runtime.call(RuntimeAbi.JSON_PARSE, address, length))
                .isInstanceOf(ChicoryException.class);
        FailureRecord record = runtime.failureRecord();
        assertThat(record.describesTrapAfter(snapshot)).isTrue();
        return record.cause();
    }

    @Test
    void endsTheCallOnADocumentNestedPastWhatOneMayBe() {
        // A walk into an array is a call, and how much stack there is is not something a caller
        // may write down. Past what a document may be nested, it is refused the way anything that
        // is not one document is refused — with a reason a caller reads — and not by the stack
        // running out, which is a fault of this module and reads to a caller as one.
        String written = "[".repeat(50_000) + "]".repeat(50_000);
        Running runtime = Running.bareRuntime();
        int snapshot = runtime.call(RuntimeAbi.FAILURE_GENERATION);
        int address = runtime.staged(written);

        assertThatThrownBy(() -> runtime.call(RuntimeAbi.JSON_PARSE, address,
                        written.getBytes(StandardCharsets.UTF_8).length))
                .isInstanceOf(ChicoryException.class);

        FailureRecord record = runtime.failureRecord();
        assertThat(record.describesTrapAfter(snapshot)).isTrue();
        assertThat(record.cause()).contains(new FailureCause.Wasm(WasmFault.MALFORMED_JSON));
    }

    @Test
    void refusesOneContainerPastTheBoundAndNotOneBefore() {
        Running runtime = Running.bareRuntime();
        String deepest = "[".repeat(200) + "]".repeat(200);
        assertThat(parsed(runtime, deepest)).isNotZero();

        String past = "[".repeat(201) + "]".repeat(201);
        int snapshot = runtime.call(RuntimeAbi.FAILURE_GENERATION);
        int address = runtime.staged(past);
        assertThatThrownBy(() -> runtime.call(RuntimeAbi.JSON_PARSE, address,
                        past.getBytes(StandardCharsets.UTF_8).length))
                .isInstanceOf(ChicoryException.class);
        assertThat(runtime.failureRecord().describesTrapAfter(snapshot)).isTrue();
    }

    @Test
    void readsAsManyContainersSideBySideAsADocumentHolds() {
        // How deep a value stands is what is bounded, not how many containers a document holds.
        // A list of records each holding a list is two containers deep, however many there are:
        // one more than a document may be nested deep is enough to say so.
        String written = "[" + "{\"tags\":[\"a\"]},".repeat(200) + "{\"tags\":[\"a\"]}]";
        Running runtime = Running.bareRuntime();

        int array = parsed(runtime, written);
        assertThat(runtime.call(RuntimeAbi.JSON_LENGTH, array)).isEqualTo(201);
    }

    @Test
    void takesADocumentNestedAsDeepAsOneMayBe() {
        // The bound is not what a model asks for. A document nested as far as anything anybody
        // writes still reads.
        String written = "[".repeat(150) + "1" + "]".repeat(150);
        Running runtime = Running.bareRuntime();

        assertThat(runtime.call(RuntimeAbi.JSON_PARSE, runtime.staged(written),
                        written.getBytes(StandardCharsets.UTF_8).length))
                .describedAs("what a document nested that far comes to").isNotZero();
    }

    @Test
    void readsBackWhatItWroteForEveryScalarItWrites() {
        Running runtime = Running.bareRuntime();

        assertThat(runtime.textOf(runtime.callPacked(RuntimeAbi.JSON_WRITE_INT, 0))).isEqualTo("0");
        assertThat(runtime.textOf(runtime.callPacked(RuntimeAbi.JSON_WRITE_INT, 42))).isEqualTo("42");
        assertThat(runtime.textOf(runtime.callPacked(RuntimeAbi.JSON_WRITE_INT, -42))).isEqualTo("-42");
        assertThat(runtime.textOf(runtime.callPacked(RuntimeAbi.JSON_WRITE_INT, Long.MIN_VALUE)))
                .isEqualTo(Long.toString(Long.MIN_VALUE));
        assertThat(runtime.textOf(runtime.callPacked(RuntimeAbi.JSON_WRITE_INT, Long.MAX_VALUE)))
                .isEqualTo(Long.toString(Long.MAX_VALUE));
        assertThat(runtime.textOf(runtime.callPacked(RuntimeAbi.JSON_WRITE_BOOL, 1))).isEqualTo("true");
        assertThat(runtime.textOf(runtime.callPacked(RuntimeAbi.JSON_WRITE_BOOL, 0))).isEqualTo("false");
    }

    @Test
    void writesAStringSoThatReadingItBackGivesTheSameText() {
        Running runtime = Running.bareRuntime();
        String text = "a\"b\\c\nd\te\u0001f😀ご";
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        int address = runtime.staged(text);

        long written = runtime.callPacked(RuntimeAbi.JSON_WRITE_STRING, address, utf8.length);
        int reparsed = runtime.call(RuntimeAbi.JSON_PARSE,
                RuntimeAbi.pointerOf(written), RuntimeAbi.lengthOf(written));

        assertThat(textAt(runtime, reparsed)).isEqualTo(text);
    }

    private static JsonTag tagOf(Running runtime, String document) {
        return JsonTag.of(runtime.call(RuntimeAbi.JSON_TAG, parsed(runtime, document))).orElseThrow();
    }

    private static int parsed(Running runtime, String document) {
        byte[] utf8 = document.getBytes(StandardCharsets.UTF_8);
        return runtime.call(RuntimeAbi.JSON_PARSE, runtime.staged(document), utf8.length);
    }

    private static int element(Running runtime, int array, int index) {
        return runtime.call(RuntimeAbi.JSON_ELEMENT, array, index);
    }

    private static String textAt(Running runtime, int cell) {
        int bytes = runtime.call(RuntimeAbi.JSON_BYTES, cell);
        int length = runtime.call(RuntimeAbi.JSON_LENGTH, cell);
        return new String(runtime.read(bytes, length), StandardCharsets.UTF_8);
    }
}
