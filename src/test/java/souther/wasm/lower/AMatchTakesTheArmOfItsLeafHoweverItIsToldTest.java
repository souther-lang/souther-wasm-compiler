package souther.wasm.lower;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import souther.wasm.Compiled;
import souther.wasm.Running;

/**
 * Which arm a value takes is the arm its leaf is in, however many leaves there are and however many
 * arms they are in, and however the leaf is told (issue #77): by comparing, by a lookup and the arms
 * asked in turn, by a lookup and one jump, or by whichever the rule says costs less.
 *
 * <p>Each way is asked for outright, so that none is held to the answer only where the rule happens
 * to choose it: a test of a way that depended on where the rule changes its mind would stop testing
 * it, with nothing failing, the day the rule moved. What the rule chooses is pinned apart, below.
 */
class AMatchTakesTheArmOfItsLeafHoweverItIsToldTest {

    /**
     * One cut for each kind of match the ways tell differently: two leaves, the fewest, in two
     * arms; nine in four arms, several leaves to several arms; and ninety in two arms, where the one
     * arm tested covers more leaves than the rule compares one by one (CALL_COST and a probe), so
     * that by cost the match compares and that arm alone is told by a lookup. Each arm is asked
     * of its first, middle and last leaf: which arm a leaf takes depends on the arm it is in and
     * not on its place among the arm's leaves, so the leaves between say nothing those do not.
     */
    @Test
    void everyWayOfTellingGivesEveryLeafOfRandomlyCutSumsTheArmItIsIn() {
        Random random = new Random(2024);
        int[][] cuts = {{2, 2}, {9, 4}, {90, 2}};
        for (int[] cut : cuts) {
            int leaves = cut[0];
            int arms = cut[1];
            List<Integer> order = new ArrayList<>(IntStream.range(0, leaves).boxed().toList());
            Collections.shuffle(order, random);
            // Each leaf to an arm, every arm with at least one.
            int[] armOf = new int[leaves];
            for (int i = 0; i < leaves; i++) {
                armOf[order.get(i)] = i < arms ? i : random.nextInt(arms);
            }
            String source = cut(leaves, arms, armOf);
            for (LeafTelling telling : LeafTelling.values()) {
                Running module = module(source, telling);
                for (int arm = 0; arm < arms; arm++) {
                    int taken = arm;
                    int[] in = IntStream.range(0, leaves).filter(i -> armOf[i] == taken).toArray();
                    for (int leaf : new int[] {in[0], in[in.length / 2], in[in.length - 1]}) {
                        assertThat(answer(module, "cut.which", "[\"L" + leaf + "\"]"))
                                .as("%s, %d leaves in %d arms, leaf %d", telling, leaves, arms, leaf)
                                .isEqualTo("{\"value\":" + (arm + 1) + "}");
                    }
                }
            }
        }
    }

    /**
     * More arms than the rule compares, and more than 127 tested, so that a jump's count of arms
     * and its default take more than a byte to write: the first, the middle and the last arm
     * tested, and the last arm, which is no arm tested but what no other takes, over two leaves.
     * By a jump, that is where the lookup finds nothing and the jump goes to its default; by a
     * lookup and the arms asked in turn, where none of them is the number it gave.
     */
    @Test
    void aMatchOverManyArmsTakesEachOfThem() {
        for (LeafTelling telling : LeafTelling.values()) {
            Running module = module(MANY, telling);
            for (int leaf : new int[] {0, 64, 127, 128, 129}) {
                assertThat(answer(module, "cut.which", "[\"L" + leaf + "\"]"))
                        .as("%s, leaf %d", telling, leaf)
                        .isEqualTo("{\"value\":" + (Math.min(leaf, 128) + 1) + "}");
            }
        }
    }

    /**
     * A match inside an arm of a match, each told every way: the labels a jump goes to are counted
     * from where it is, so what is opened around it, and what an arm opens within it, has to be.
     * The inner match is in the first, a middle and the last arm tested, and a few leaves are
     * enough: each way is asked for outright, so no size is needed to choose it.
     */
    @Test
    void aMatchInsideAnArmTakesItsOwnArm() {
        int leaves = 6;
        String declared = IntStream.range(0, leaves).mapToObj(i -> "data X" + i + "\ndata Y" + i)
                .collect(Collectors.joining("\n"));
        String xs = IntStream.range(0, leaves).mapToObj(i -> "X" + i).collect(Collectors.joining(" | "));
        String ys = IntStream.range(0, leaves).mapToObj(i -> "Y" + i).collect(Collectors.joining(" | "));
        StringBuilder outer = new StringBuilder();
        for (int x = 0; x < leaves; x++) {
            if (x % 2 == 0) {
                outer.append("    | X").append(x).append(" -> match y with\n");
                for (int y = 0; y < leaves; y++) {
                    outer.append("        | Y").append(y).append(" -> ").append(1000 * (x + 1) + y).append('\n');
                }
            } else {
                outer.append("    | X").append(x).append(" -> ").append(x).append('\n');
            }
        }
        String source = "module nest\n\n" + declared + "\n\ndata X = " + xs + "\n\ndata Y = " + ys + "\n\n"
                + "behavior which : (x: X, y: Y) -> Int\n\nlet which (x, y) = match x with\n" + outer;

        for (LeafTelling telling : LeafTelling.values()) {
            Running module = module(source, telling);
            for (int x : new int[] {0, 2, 4, 5, 1}) {
                for (int y : new int[] {0, 2, 5}) {
                    int expected = x % 2 == 0 ? 1000 * (x + 1) + y : x;
                    assertThat(answer(module, "nest.which", "[\"X" + x + "\",\"Y" + y + "\"]"))
                            .as("%s, x %d, y %d", telling, x, y).isEqualTo("{\"value\":" + expected + "}");
                }
            }
        }
    }

    /**
     * What the rule chooses, where this PR says it does: comparing a match of a few dozen arms, a
     * jump over a hundred and more. Read off the module the rule writes, which is the module of the
     * way it chose and not the module of the others: so a change to the rule that moves these points
     * fails here, and the tests above, which no longer depend on them, go on testing every way.
     */
    @Test
    void theRuleComparesAFewDozenArmsAndJumpsOverAHundredAndMore() {
        String few = cut(34, 34, IntStream.range(0, 34).toArray());
        String many = MANY;

        assertThat(bytes(few, LeafTelling.BY_COST)).isEqualTo(bytes(few, LeafTelling.COMPARING));
        assertThat(bytes(few, LeafTelling.BY_COST)).isNotEqualTo(bytes(few, LeafTelling.JUMPING));
        assertThat(bytes(many, LeafTelling.BY_COST)).isEqualTo(bytes(many, LeafTelling.JUMPING));
        assertThat(bytes(many, LeafTelling.BY_COST)).isNotEqualTo(bytes(many, LeafTelling.COMPARING));
        assertThat(bytes(many, LeafTelling.JUMPING)).isNotEqualTo(bytes(many, LeafTelling.LOOKING_UP));
    }

    /** A hundred and thirty leaves in a hundred and twenty-nine arms, the last over the last two. */
    private static final String MANY = cut(130, 129, IntStream.range(0, 130).map(i -> Math.min(i, 128)).toArray());

    private static byte[] bytes(String source, LeafTelling telling) {
        return Compiled.module(Compiled.program(List.of(source)), telling);
    }

    private static Running module(String source, LeafTelling telling) {
        return Running.linked(bytes(source, telling));
    }

    /** A sum of {@code leaves} leaves matched by {@code arms} arms, each leaf in the arm {@code armOf} says. */
    private static String cut(int leaves, int arms, int[] armOf) {
        String declared = IntStream.range(0, leaves).mapToObj(i -> "data L" + i).collect(Collectors.joining("\n"));
        String sum = IntStream.range(0, leaves).mapToObj(i -> "L" + i).collect(Collectors.joining(" | "));
        StringBuilder match = new StringBuilder();
        for (int arm = 0; arm < arms; arm++) {
            int taken = arm;
            String covered = IntStream.range(0, leaves).filter(i -> armOf[i] == taken)
                    .mapToObj(i -> "L" + i).collect(Collectors.joining(" | "));
            match.append("    | ").append(covered).append(" -> ").append(arm + 1).append('\n');
        }
        return "module cut\n\n" + declared + "\n\ndata W = " + sum + "\n\n"
                + "behavior which : (x: W) -> Int\n\nlet which (x) = match x with\n" + match;
    }

    private static String answer(Running module, String export, String arguments) {
        int address = module.staged(arguments);
        long[] answer = module.callWithString(export, address, arguments.getBytes(StandardCharsets.UTF_8).length);
        return new String(module.read((int) answer[0], (int) answer[1]), StandardCharsets.UTF_8);
    }
}
