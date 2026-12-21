package souther.wasm.lower;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import souther.wasm.Compiled;
import souther.wasm.Running;
import souther.wasm.abi.FailureCause;
import souther.wasm.abi.FailureRecord;
import souther.wasm.abi.WasmFault;

/**
 * A behavior the model declares and something outside implements.
 *
 * <p>What crosses is what crosses the other way: the arguments as one array, the answer as one
 * value, both written as the documents a caller writes. So a host implements one the way it calls
 * one, and knows nothing of how this module holds a value.
 *
 * <p>The host is handed a number for which behavior it is, runs it once, and puts the answer in this
 * module's arena through the module's own allocator, answering where it is and how long. The
 * length is known before anything is allocated, so no answer is too long for where it goes.
 */
class AnInjectedBehaviorIsTheHostsToImplementTest {

    private static final String SOURCE = """
            module pricing

            data Rate = { per: Int }

            behavior rateOf : (name: String) -> Rate

            behavior twice : (name: String) -> Int depends on rateOf

            let twice (name, rateOf) = rateOf(name).per + rateOf(name).per
            """;

    @Test
    void reachesOutForWhatTheModelDidNotWrite() {
        List<String> asked = new ArrayList<>();
        Host host = Host.answering(SOURCE, arguments -> {
            asked.add(arguments);
            return "{\"per\":7}";
        });

        assertThat(host.answerOf("pricing.twice", "[\"ordinary\"]")).isEqualTo("{\"value\":14}");
        assertThat(asked).containsExactly("[\"ordinary\"]", "[\"ordinary\"]");
    }

    @Test
    void readsWhatCameBackAsTheTypeTheDeclarationAnswers() {
        Host host = Host.answering(SOURCE, arguments -> "{\"per\":3}");

        assertThat(host.answerOf("pricing.rateOf", "[\"any\"]"))
                .isEqualTo("{\"value\":{\"per\":3}}");
    }

    @Test
    void handsOverEveryArgumentAsTheArrayACallIs() {
        List<String> asked = new ArrayList<>();
        Host host = Host.answering("""
                module pricing

                behavior quoted : (name: String, count: Int, urgent: Bool) -> Int

                behavior asked : (name: String, count: Int) -> Int depends on quoted

                let asked (name, count, quoted) = quoted(name, count, true)
                """, arguments -> {
            asked.add(arguments);
            return "5";
        });

        assertThat(host.answerOf("pricing.asked", "[\"a\",2]")).isEqualTo("{\"value\":5}");
        assertThat(asked).containsExactly("[\"a\",2,true]");
    }

    @Test
    void reachesOutOnceWhateverTheLengthOfTheAnswer() {
        Host host = Host.answering(WORDING, arguments -> "\"" + "x".repeat(
                Integer.parseInt(arguments.substring(1, arguments.length() - 1))) + "\"");

        // Past the 256 bytes a buffer offered ahead of the answer once held, and past the 64 KiB
        // the memory starts with, which the answer has to grow it for.
        for (int length : new int[] {200, 255, 1000, 70_000}) {
            int before = host.tries();

            assertThat(host.answerOf("wording.echoed", "[" + length + "]"))
                    .isEqualTo("{\"value\":\"" + "x".repeat(length) + "\"}");
            assertThat(host.tries() - before).describedAs("tries for %d", length).isEqualTo(1);
        }
    }

    @Test
    void takesTheLengthOfAnAnswerInBytesAndNotInCharacters() {
        String wide = "日本語🍣".repeat(100);
        Host host = Host.answering(WORDING, arguments -> "\"" + wide + "\"");

        assertThat(host.answerOf("wording.echoed", "[1]"))
                .isEqualTo("{\"value\":\"" + wide + "\"}");
        assertThat(host.tries()).isEqualTo(1);
    }

    private static final String PROBE = """
            module example.probe

            data Id = Int
                invariant value >= 1

            data Title = String
                invariant String.length(value) >= 1

            data Row = { id: Id, title: Title }

            behavior storeRow : (title: Title) -> Row

            behavior readRows : () -> List<Row>
            """;

    @Test
    void endsTheCallWhereAnAnswerBreaksARuleOfItsType() {
        Host host = Host.answering(PROBE, arguments -> "{\"id\":0,\"title\":\"milk\"}");

        Ending ended = host.endingOf("example.probe.storeRow", "[\"milk\"]");

        assertThat(ended.record().cause())
                .contains(new FailureCause.Wasm(WasmFault.INVALID_HOST_ANSWER));
        assertThat(ended.issues()).contains("\"path\":\"/id\",\"code\":\"out_of_range\"")
                .doesNotContain("/title");
    }

    @Test
    void saysWhereEachPartOfAWrongAnswerIsWrong() {
        assertThat(Host.answering(PROBE, arguments -> "{\"id\":2}")
                .endingOf("example.probe.storeRow", "[\"milk\"]").issues())
                .contains("\"path\":\"/title\",\"code\":\"required\"");
        assertThat(Host.answering(PROBE, arguments -> "\"not a row\"")
                .endingOf("example.probe.storeRow", "[\"milk\"]").issues())
                .contains("\"path\":\"\",\"code\":\"type_mismatch\"");
        assertThat(Host.answering(PROBE, arguments -> "[{\"id\":1,\"title\":\"a\"},{\"id\":0,\"title\":\"\"}]")
                .endingOf("example.probe.readRows", "[]").issues())
                .contains("\"path\":\"/1/id\"", "\"path\":\"/1/title\"")
                .doesNotContain("\"path\":\"/0");
    }

    @Test
    void endsTheCallWhereAnAnswerIsNotJsonAsTheHostsAndNotTheCallers() {
        // Text that is not one document is the host's contract broken as much as a field missing
        // is, and not the caller's arguments being malformed, which a reason of its own says.
        for (String answer : List.of("nope", "{\"id\":1", "{\"id\":1,\"title\":\"a\"} trailing")) {
            Ending ended = Host.answering(PROBE, arguments -> answer)
                    .endingOf("example.probe.storeRow", "[\"milk\"]");

            assertThat(ended.record().cause()).describedAs(answer)
                    .contains(new FailureCause.Wasm(WasmFault.INVALID_HOST_ANSWER));
            assertThat(ended.behavior()).isEqualTo("example.probe.storeRow");
            assertThat(ended.issues()).describedAs(answer).isEqualTo("{\"issues\":[{\"path\":\"\","
                    + "\"code\":\"invalid_format\",\"messageKey\":\"invalid_format.json\",\"meta\":{}}]}");
        }
    }

    @Test
    void namesTheBehaviorWhoseAnswerWasWrong() {
        Host host = Host.answering(PROBE, arguments -> "{}");

        for (String behavior : List.of("storeRow", "readRows")) {
            String arguments = behavior.equals("storeRow") ? "[\"milk\"]" : "[]";
            Ending ended = host.endingOf("example.probe." + behavior, arguments);

            assertThat(ended.record().descriptor()).isNotZero();
            assertThat(ended.behavior()).isEqualTo("example.probe." + behavior);
        }
    }

    @Test
    void runsNothingOfTheBodyOnAWrongAnswer() {
        Host host = Host.answering(SOURCE, arguments -> "{\"per\":\"seven\"}");

        Ending ended = host.endingOf("pricing.twice", "[\"ordinary\"]");

        assertThat(ended.record().cause())
                .contains(new FailureCause.Wasm(WasmFault.INVALID_HOST_ANSWER));
        assertThat(ended.issues()).contains("\"path\":\"/per\"");
        assertThat(host.tries()).describedAs("the second reaching out").isEqualTo(1);
    }

    @Test
    void answersTheNextCallAfterAWrongAnswer() {
        String[] answer = {"{\"id\":0,\"title\":\"\"}"};
        Host host = Host.answering(PROBE, arguments -> answer[0]);

        host.endingOf("example.probe.storeRow", "[\"milk\"]");
        answer[0] = "{\"id\":1,\"title\":\"milk\"}";

        assertThat(host.answerOf("example.probe.storeRow", "[\"milk\"]"))
                .isEqualTo("{\"value\":{\"id\":1,\"title\":\"milk\"}}");
    }

    /**
     * Why a call ended, and for an invalid answer which behavior's it was and what the issues
     * said, read where the record points before the arena was reset.
     */
    private record Ending(FailureRecord record, String behavior, String issues) {
    }

    private static final String WORDING = """
            module wording

            behavior nameOf : (n: Int) -> String

            behavior echoed : (n: Int) -> String depends on nameOf

            let echoed (n, nameOf) = nameOf(n)
            """;

    /** A module with something outside standing behind the behaviors the model did not write. */
    private static final class Host {

        private Running running;
        private int tries;

        static Host answering(String source, Function<String, String> implementation) {
            Host host = new Host();
            host.running = Running.answeredBy(Compiled.module(Compiled.program(List.of(source))),
                    (reachOut, arguments) -> {
                        host.tries++;
                        return implementation.apply(arguments);
                    });
            return host;
        }

        int tries() {
            return tries;
        }

        /** A call that ended rather than answer, and the arena it took handed back. */
        Ending endingOf(String export, String arguments) {
            return running.endingOf(export, arguments, record -> new Ending(record,
                    running.textOf(record.aux0()), running.textOf(record.aux1())));
        }

        String answerOf(String export, String arguments) {
            return running.answerOf(export, arguments);
        }
    }
}
