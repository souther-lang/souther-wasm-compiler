package souther.wasm.lower;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import souther.wasm.Compiled;
import souther.wasm.Running;

/**
 * The combinators a program writes over a list, which are folds over what the library declares.
 *
 * <p>A block written where a value goes leaves the body it was written in, so what it reads from
 * there travels with it. A fold that grows a list is one walk with one answer, and is written as
 * one rather than as a list built and thrown away per element.
 */
class AWalkOverAListRunsItsStepTest {

    /**
     * How deep the recursions below go, run on a stack of {@link #SHALLOW} bytes. A recursion that
     * is not a loop of the same shape ({@code n + climb(n - 1)}) ran out of that stack at between
     * 150 frames, before the interpreter is compiled, and 500, after; on the -Xss4m the tests run
     * with it held at most 14,500, which is 900 on a sixteenth of it. Two thousand is more than
     * twice any of these, so a walk that took a frame per step would run out of stack here, and one
     * that goes back to the top does not, at a tenth of the steps the default stack would ask for.
     */
    private static final int DEEPER = 2_000;

    private static final long SHALLOW = 256 * 1024;

    private static final String FOLDING = """
            module counting

            behavior total : (xs: List<Int>) -> Int

            let total (xs) = List.fold((acc, x) -> acc + x, 0, xs)

            behavior allPositive : (xs: List<Int>) -> Bool

            let allPositive (xs) = List.all(x -> x > 0, xs)
            """;

    @Test
    void answersWhatTheStepMadeOfEachElement() {
        Running module = compiled("""
                module counting

                behavior doubled : (xs: List<Int>) -> List<Int>

                let doubled (xs) = List.map(x -> x + x, xs)
                """);

        assertThat(answerOf(module, "counting.doubled", "[[1,2,3]]"))
                .isEqualTo("{\"value\":[2,4,6]}");
        assertThat(answerOf(module, "counting.doubled", "[[]]")).isEqualTo("{\"value\":[]}");
    }

    @Test
    void walksAListLongerThanTheStackIsDeep() {
        // List.fold is written as a recursion over the list, which would take a frame per element
        // if each step were a call. A call that answers for its caller goes back to the top of the
        // body instead, so the walk runs in one frame however long the list is.
        Running module = compiled(FOLDING);
        String xs = java.util.stream.IntStream.range(0, DEEPER)
                .mapToObj(Integer::toString)
                .collect(java.util.stream.Collectors.joining(",", "[[", "]]"));

        assertThat(onAShallowStack(() -> answerOf(module, "counting.total", xs)))
                .isEqualTo("{\"value\":" + ((long) DEEPER * (DEEPER - 1) / 2) + "}");
    }

    @Test
    void goesBackToTheTopOfARecursionAProgramWrote() {
        Running module = compiled("""
                module counting

                behavior down : (n: Int, acc: Int) -> Int

                partial let countDown (n: Int, acc: Int): Int =
                    if n == 0 then acc else countDown(n - 1, acc + n)

                let down (n, acc) = countDown(n, acc)
                """);

        assertThat(onAShallowStack(() -> answerOf(module, "counting.down", "[" + DEEPER + ",0]")))
                .isEqualTo("{\"value\":" + sumTo(DEEPER) + "}");
        // The arguments are all worked out before any is put back: the second reads the first.
        assertThat(answerOf(module, "counting.down", "[3,0]")).isEqualTo("{\"value\":6}");
    }

    @Test
    void goesBackToTheTopFromEveryWayAnAttemptedConstructionTakes() {
        // Each way an attempt goes on is the answer of the recursion it is in, so a recursion
        // through any of them goes back to the top like one through a condition does.
        Running module = compiled("""
                module counting

                data Positive = { n: Int }
                    invariant kept = n > 0

                data Small = { n: Int }
                    invariant small = n < 10

                behavior down : (n: Int, acc: Int) -> Int constructs Positive

                partial let summed (n: Int, acc: Int): Int =
                    if Positive { n = n } as p then summed(p.n - 1, acc + p.n) else acc

                let down (n, acc) = summed(n, acc)

                behavior named : (n: Int, steps: Int) -> Int constructs Small

                partial let shrunk (n: Int, steps: Int): Int =
                    if Small { n = n } as s then steps
                    else | small -> shrunk(n - 1, steps + 1)

                let named (n, steps) = shrunk(n, steps)

                behavior any : (n: Int, steps: Int) -> Int constructs Small

                partial let lowered (n: Int, steps: Int): Int =
                    if Small { n = n } as s then steps else lowered(n - 1, steps + 1)

                let any (n, steps) = lowered(n, steps)
                """);

        // From DEEPER + 9 down to 9, the first that is Small: DEEPER steps.
        assertThat(onAShallowStack(() -> answerOf(module, "counting.down", "[" + DEEPER + ",0]")))
                .isEqualTo("{\"value\":" + sumTo(DEEPER) + "}");
        assertThat(onAShallowStack(() -> answerOf(module, "counting.named", "[" + (DEEPER + 9) + ",0]")))
                .isEqualTo("{\"value\":" + DEEPER + "}");
        assertThat(onAShallowStack(() -> answerOf(module, "counting.any", "[" + (DEEPER + 9) + ",0]")))
                .isEqualTo("{\"value\":" + DEEPER + "}");
    }

    @Test
    void keepsWhatTheStepHeldFor() {
        Running module = compiled("""
                module counting

                behavior positives : (xs: List<Int>) -> List<Int>

                let positives (xs) = List.filter(x -> x > 0, xs)
                """);

        assertThat(answerOf(module, "counting.positives", "[[1,-2,3,0]]"))
                .isEqualTo("{\"value\":[1,3]}");
    }

    @Test
    void carriesWhatTheBlockReadFromAroundIt() {
        Running module = compiled("""
                module counting

                behavior raised : (by: Int, xs: List<Int>) -> List<Int>

                let raised (by, xs) = List.map(x -> x + by, xs)
                """);

        assertThat(answerOf(module, "counting.raised", "[10,[1,2]]"))
                .isEqualTo("{\"value\":[11,12]}");
    }

    @Test
    void foldsToSomethingThatIsNotAList() {
        Running module = compiled(FOLDING);

        assertThat(answerOf(module, "counting.total", "[[1,2,3]]")).isEqualTo("{\"value\":6}");
        assertThat(answerOf(module, "counting.total", "[[]]")).isEqualTo("{\"value\":0}");
        assertThat(answerOf(module, "counting.allPositive", "[[1,2]]")).isEqualTo("{\"value\":true}");
        assertThat(answerOf(module, "counting.allPositive", "[[1,0]]")).isEqualTo("{\"value\":false}");
    }

    @Test
    void holdsEverythingAWalkGrewPastTheRoomItStartedWith() {
        Running module = compiled("""
                module counting

                behavior doubled : (xs: List<Int>) -> List<Int>

                let doubled (xs) = List.map(x -> x + x, xs)
                """);

        StringBuilder written = new StringBuilder("[[");
        StringBuilder expected = new StringBuilder("{\"value\":[");
        for (int i = 0; i < 40; i++) {
            written.append(i > 0 ? "," : "").append(i);
            expected.append(i > 0 ? "," : "").append(i * 2);
        }

        assertThat(answerOf(module, "counting.doubled", written.append("]]").toString()))
                .isEqualTo(expected.append("]}").toString());
    }

    @Test
    void growsAMapOutOfAList() {
        Running module = compiled("""
                module counting

                behavior byName : (xs: List<Int>) -> Map<String, Int>

                let byName (xs) = List.fold(
                    (acc, x) -> Map.insert(String.fromInt(x), x, acc), Map.empty, xs)
                """);

        assertThat(answerOf(module, "counting.byName", "[[2,1]]"))
                .isEqualTo("{\"value\":{\"1\":1,\"2\":2}}");
        assertThat(answerOf(module, "counting.byName", "[[]]")).isEqualTo("{\"value\":{}}");
    }

    @Test
    void findsTheFirstElementAStepHoldsFor() {
        Running module = compiled("""
                module counting

                behavior firstOver : (n: Int, xs: List<Int>) -> Int

                let firstOver (n, xs) = match List.find(x -> x > n, xs) with
                    | Some found -> found
                    | None -> -1
                """);

        assertThat(answerOf(module, "counting.firstOver", "[2,[1,3,4]]")).isEqualTo("{\"value\":3}");
        assertThat(answerOf(module, "counting.firstOver", "[9,[1,3,4]]")).isEqualTo("{\"value\":-1}");
    }

    @Test
    void walksAListOfShapes() {
        Running module = compiled("""
                module drawing

                data Point = { x: Int, y: Int }

                behavior xs : (ps: List<Point>) -> List<Int>

                let xs (ps) = List.map(p -> p.x, ps)
                """);

        assertThat(answerOf(module, "drawing.xs", "[[{\"x\":1,\"y\":2},{\"x\":3,\"y\":4}]]"))
                .isEqualTo("{\"value\":[1,3]}");
    }

    /** What {@code asked} answers, asked on a thread whose stack is {@link #SHALLOW} bytes. */
    private static String onAShallowStack(java.util.function.Supplier<String> asked) {
        String[] answered = new String[1];
        Throwable[] thrown = new Throwable[1];
        Thread thread = new Thread(null, () -> {
            try {
                answered[0] = asked.get();
            } catch (Throwable failed) {
                thrown[0] = failed;
            }
        }, "shallow", SHALLOW);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
        if (thrown[0] != null) {
            throw new AssertionError("ended on a stack of " + SHALLOW + " bytes", thrown[0]);
        }
        return answered[0];
    }

    private static long sumTo(int n) {
        return (long) n * (n + 1) / 2;
    }

    private static Running compiled(String... sources) {
        return Running.linked(Compiled.module(Compiled.program(List.of(sources))));
    }

    private static String answerOf(Running module, String export, String arguments) {
        int address = module.staged(arguments);
        long[] answer = module.callWithString(
                export, address, arguments.getBytes(StandardCharsets.UTF_8).length);
        return new String(module.read((int) answer[0], (int) answer[1]), StandardCharsets.UTF_8);
    }
}
