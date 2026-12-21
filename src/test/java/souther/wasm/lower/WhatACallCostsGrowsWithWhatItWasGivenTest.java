package souther.wasm.lower;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import souther.wasm.Compiled;
import souther.wasm.Running;

/**
 * How a call's cost grows with how much it was given.
 *
 * <p>Not how long one takes — that is the machine's answer and a different one every time. What is
 * asked here is the shape of the growth, which is the program's: four times as much to read should
 * cost about four times as much, and a step that asks every part about every other part costs
 * sixteen times as much instead. Three of these did, and every test passed while they did, because
 * a test that hands over three of something cannot tell the two apart.
 *
 * <p>What a call costs is counted, in the instructions it runs and the room it takes
 * ({@link Running#costOf}), and not timed: a count is the same on every run and every machine, so
 * one call of each size says the shape, and fifty and two hundred are enough to tell the two apart.
 * Counted, these come to between four and five for four times as much, and a walk asking every
 * element about every other one to fifteen.
 */
class WhatACallCostsGrowsWithWhatItWasGivenTest {

    /**
     * How much more four times as much may cost: between the four and a half or so the shape with
     * nothing else in it comes to, merging runs included, and the sixteen asking every pair does.
     */
    private static final double NOT_EVERY_PAIR = 9.0;

    /**
     * How much more room four times as much may take, for a call whose cost is the room it takes:
     * a call keeping one copy of what it holds takes four times as much, one keeping a tree of it
     * about five, and one copying all of it at every change sixteen, which at these sizes, what
     * every call takes whatever it is given still counting, comes to twelve.
     */
    private static final double ROOM_NOT_EVERY_PAIR = 8.0;

    /** Enough that what a call costs whatever it is given is small beside what it is given. */
    private static final int SMALLER = 50;
    private static final int LARGER = 4 * SMALLER;

    /** One module for every test: a call leaves nothing behind but what the arena hands back. */
    private static final Running MODULE = Running.counted(Compiled.module(Compiled.program(
            List.of("""

                module growing

                behavior members : (m: Map<String, Int>) -> Int

                let members (m) = Map.size(m)

                behavior ordered : (xs: List<Int>) -> Int

                let ordered (xs) = Option.withDefault(0, List.get(0, List.sort(xs)))

                behavior members2 : (xs: Set<Int>) -> Int

                let members2 (xs) = Set.size(xs)

                behavior gathered : (xs: List<Int>) -> Int

                let gathered (xs) = Set.size(Set.fromList(xs))

                behavior together : (a: Set<Int>, b: Set<Int>) -> Int

                let together (a, b) = Set.size(Set.union(a, b))

                behavior keyed : (xs: List<Int>) -> Int

                let keyed (xs) = Map.size(Map.fromList(List.map(x -> (String.fromInt(x), x), xs)))

                behavior nested : (xs: List<Int>) -> Int

                let nested (xs) = Map.size(
                    List.fold((acc, x) -> Map.insert(Map.singleton(x, x), x, acc), Map.empty, xs))

                behavior tallied : (xs: List<String>) -> Int

                let tallied (xs) = Map.size(
                    List.fold((acc, x) -> Map.insert(x, 1, acc), Map.empty, xs))

                behavior dropped : (xs: List<Int>) -> Int

                let dropped (xs) = List.length(List.drop(1, xs))

                behavior paired : (xs: List<Int>) -> Int

                let paired (xs) = {
                    let (n, m) = List.fold((acc, x) -> {
                        let (i, held) = acc
                        (i + 1, Map.insert(x, i, held))
                    }, (0, Map.empty), xs)
                    n + Map.size(m)
                }

                behavior inserted : (xs: List<Int>) -> Int

                let inserted (xs) = Set.size(List.fold((s, x) -> Set.insert(x, s), Set.empty, xs))

                behavior removed : (xs: List<Int>) -> Int

                let removed (xs) = Set.size(
                    List.fold((s, x) -> Set.remove(x, s), Set.fromList(xs), xs))

                behavior unkeyed : (xs: List<Int>) -> Int

                let unkeyed (xs) = Map.size(List.fold((m, x) -> Map.remove(x, m),
                    Map.fromList(List.map(x -> (x, x), xs)), xs))
                """))));

    @Test
    void readsAnObjectByAboutAsMuchAgainForTwiceAsManyMembers() {
        assertThat(growth("growing.members", WhatACallCostsGrowsWithWhatItWasGivenTest::object))
                .isLessThan(NOT_EVERY_PAIR);
    }

    @Test
    void sortsAListByAboutAsMuchAgainForTwiceAsManyElements() {
        // Descending, which is the order a sort that moves one element at a time is worst at.
        assertThat(growth("growing.ordered", WhatACallCostsGrowsWithWhatItWasGivenTest::descending))
                .isLessThan(NOT_EVERY_PAIR);
    }

    @Test
    void settlesASetByAboutAsMuchAgainForTwiceAsManyMembers() {
        assertThat(growth("growing.members2", WhatACallCostsGrowsWithWhatItWasGivenTest::descending))
                .isLessThan(NOT_EVERY_PAIR);
    }

    @Test
    void makesASetOutOfAListByAboutAsMuchAgainForTwiceAsManyElements() {
        assertThat(growth("growing.gathered", WhatACallCostsGrowsWithWhatItWasGivenTest::descending))
                .isLessThan(NOT_EVERY_PAIR);
    }

    @Test
    void putsTwoSetsTogetherByAboutAsMuchAgainForTwiceAsManyMembers() {
        assertThat(growth("growing.together", WhatACallCostsGrowsWithWhatItWasGivenTest::twoSets))
                .isLessThan(NOT_EVERY_PAIR);
    }

    @Test
    void makesAMapOutOfPairsByAboutAsMuchAgainForTwiceAsManyPairs() {
        assertThat(growth("growing.keyed", WhatACallCostsGrowsWithWhatItWasGivenTest::descending))
                .isLessThan(NOT_EVERY_PAIR);
    }

    @Test
    void growsAMapOutOfKeysInDescendingOrderByAboutAsMuchAgainForTwiceAsMany() {
        // Each key comes before every key already put in, which is the order a map kept in its own
        // order while it grows is worst at: every entry moves for every one put in.
        assertThat(growth("growing.tallied",
                WhatACallCostsGrowsWithWhatItWasGivenTest::descendingKeys))
                .isLessThan(NOT_EVERY_PAIR);
    }

    @Test
    void growsAMapKeyedByMapsByAboutAsMuchAgainForTwiceAsMany() {
        // Every key is a map of one entry and every one holds as many entries as the others, so a
        // hash that read how many a map holds and not what it holds would be one hash for all of
        // them, and every key put in would be compared with every key before it.
        assertThat(growth("growing.nested", WhatACallCostsGrowsWithWhatItWasGivenTest::descending))
                .isLessThan(NOT_EVERY_PAIR);
    }

    /**
     * A collection a walk changes one member at a time where the compiler cannot see that nothing
     * else holds it — inside a pair, as `List.drop`, `List.distinct` and `List.partition` hold
     * theirs, or taken out — is a new collection each time, and the one it was made from
     * is still there. Each of these copied every member each time, and `List.drop` over sixty-four
     * thousand elements ran out of memory where the JVM answers.
     */
    @Test
    void changesACollectionOneMemberAtATimeInAboutAsMuchRoomAgainForTwiceAsMany() {
        // One for each way a member goes in or out: a list joined on inside a pair, a set's member
        // put in and taken out, a map's entry put in outside a walk that grows only the map, and
        // taken out. What copying every member costs is room.
        for (String export : List.of("growing.dropped", "growing.inserted", "growing.removed",
                "growing.paired", "growing.unkeyed")) {
            assertThat((double) MODULE.costOf(export, descending(LARGER)).room()
                    / MODULE.costOf(export, descending(SMALLER)).room())
                    .describedAs(export)
                    .isLessThan(ROOM_NOT_EVERY_PAIR);
        }
    }

    /** How many times as many instructions a call given four times as much runs. */
    private static double growth(String export, IntFunction<String> given) {
        return (double) MODULE.costOf(export, given.apply(LARGER)).instructions()
                / MODULE.costOf(export, given.apply(SMALLER)).instructions();
    }

    private static String object(int held) {
        List<String> members = new ArrayList<>();
        for (int i = held; i > 0; i--) {
            members.add("\"k" + i + "\":" + i);
        }
        return "[{" + String.join(",", members) + "}]";
    }

    /** Two sets, of the even numbers and of the odd ones, so no member of one is in the other. */
    private static String twoSets(int held) {
        return "[[" + IntStream.range(0, held).map(i -> 2 * i)
                .mapToObj(String::valueOf).collect(Collectors.joining(",")) + "],["
                + IntStream.range(0, held).map(i -> 2 * i + 1)
                .mapToObj(String::valueOf).collect(Collectors.joining(",")) + "]]";
    }

    private static String descendingKeys(int held) {
        return "[[" + IntStream.range(0, held).mapToObj(i -> "\"k" + String.format("%06d", held - i) + "\"")
                .collect(Collectors.joining(",")) + "]]";
    }

    private static String descending(int held) {
        return "[[" + IntStream.range(0, held).map(i -> held - i)
                .mapToObj(String::valueOf).collect(Collectors.joining(",")) + "]]";
    }
}
