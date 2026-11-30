package souther.wasm.lower;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.dylibso.chicory.wasm.ChicoryException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import souther.wasm.Running;
import souther.wasm.abi.FailureCause;
import souther.wasm.abi.RuntimeAbi;
import souther.wasm.abi.WasmFault;

/**
 * What an index is, and what the runtime counts on of one, held over the whole of what it may be:
 * a table the compiler writes, read by the runtime itself.
 *
 * <p>The hash is part of the ABI — the compiler lays a table out by it and the runtime probes the
 * table by it, from two implementations — so each property is read through the real runtime, over
 * every size of table, keys that share a slot, a cluster that runs round the end of the table, keys
 * that are not in it, and cells that are not leaves at all.
 */
class TheRuntimeReadsTheIndexTheCompilerWritesTest {

    private static final int UNIT = 3;

    /**
     * A runtime with a region of memory in which every word reads as a unit's kind, so that any
     * address in it is the descriptor of a unit: a key is any such address, aligned as a program's
     * descriptors are or not.
     */
    private static final class World {
        final Running runtime = Running.bareRuntime();
        final int region;
        final int words;

        /**
         * A region as large as the small cases ask: the highest word one names is 2007, and one in
         * sixty-four words hashes to a given slot of sixty-four, so 4096 holds the 24 that are looked for.
         */
        World() {
            this(4096);
        }

        World(int words) {
            this.words = words;
            region = runtime.call("__ronto_alloc", 4 * words);
            ByteBuffer held = ByteBuffer.allocate(4 * words).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < words; i++) {
                held.putInt(UNIT);
            }
            runtime.write(region, held.array());
        }

        int address(int word) {
            return region + 4 * word;
        }

        int table(Map<Integer, Integer> leaves) {
            return placed(CaseIndex.of(leaves));
        }

        int placed(byte[] bytes) {
            int at = runtime.call("__ronto_alloc", bytes.length);
            runtime.write(at, bytes);
            return at;
        }

        /** What the runtime says a table maps the leaf a unit's cell was made as to, or -1. */
        int classified(int leaf, int table) {
            return runtime.call(RuntimeAbi.CLASSIFY, runtime.call(RuntimeAbi.UNIT, leaf), table);
        }
    }

    /**
     * Keys are words of the region in a random order, and a table of the first {@code count} of them
     * is asked of each of them and of keys that come after.
     *
     * <p>A table past a few hundred keys is asked of a sample of them: the keys are at random words,
     * so 500 of them land at home slots across the whole mask, the high bits of a large one included,
     * and some away from home; a cluster that runs round the end of a table is asked by
     * {@link #keysThatShareASlotAreAllFoundAndNoOtherOne}. Asking all forty thousand is the same
     * question forty thousand times.
     */
    @Test
    void everySizeOfTableIsReadAsItIsWritten() {
        // From two slots to past what a sixteen-bit hash could number, each at the load the compiler
        // writes, and one of forty thousand keys: more than the first version of this index held.
        int[] counts = {1, 2, 3, 7, 8, 31, 100, 500, 4000, 40_000};
        int asked = 500;
        World world = new World(40_000 + asked);
        List<Integer> words = new ArrayList<>();
        for (int i = 0; i < world.words; i++) {
            words.add(i);
        }
        Collections.shuffle(words, new Random(77));
        List<String> wrong = new ArrayList<>();
        for (int count : counts) {
            Map<Integer, Integer> leaves = new LinkedHashMap<>();
            for (int i = 0; i < count; i++) {
                leaves.put(world.address(words.get(i)), i);
            }
            int table = world.table(leaves);

            for (int i = 0; i < Math.min(count, asked); i++) {
                int leaf = world.address(words.get(i));
                if (world.classified(leaf, table) != i) {
                    wrong.add(count + " keys, leaf " + leaf);
                }
            }
            for (int i = count; i < count + asked; i++) {
                if (world.classified(world.address(words.get(i)), table) != -1) {
                    wrong.add(count + " keys, a key not among them: " + world.address(words.get(i)));
                }
            }
        }
        assertThat(wrong).isEmpty();
    }

    @Test
    void keysThatShareASlotAreAllFoundAndNoOtherOne() {
        World world = new World();
        for (int home : new int[] {0, 17, 63}) {
            int mask = 63;
            List<Integer> same = new ArrayList<>();
            for (int i = 0; i < world.words && same.size() < 24; i++) {
                if (CaseIndex.hash(world.address(i), mask) == home) {
                    same.add(world.address(i));
                }
            }
            Map<Integer, Integer> leaves = new LinkedHashMap<>();
            for (int i = 0; i < 12; i++) {
                leaves.put(same.get(i), i);
            }
            // Twelve in a table of sixty-four slots, all from one slot: a cluster, which at the last
            // slot runs round to the first.
            int table = world.table(leaves);

            leaves.forEach((leaf, number) -> assertThat(world.classified(leaf, table)).isEqualTo(number));
            for (int i = 12; i < 24; i++) {
                assertThat(world.classified(same.get(i), table)).as("home %d, absent %d", home, i).isEqualTo(-1);
            }
        }
    }

    /**
     * The oracle: where a cell is well formed — made as a unit with a unit's descriptor, as a shape
     * or a newtype with that kind's, or a scalar — a table answers as {@code __souther_is} does, for
     * every leaf there is. A cell that is not well formed has no identity, and is none of them.
     */
    @Test
    void aTableAnswersAsIsDoesForEveryWellFormedCellAndNoneForTheRest() {
        World world = new World();
        // A descriptor of each kind, and the table of the program's descriptors of the scalars.
        int[] kinds = {0, 1, 2, 3, 4, 17, 12, 13, 14, 15, 16, 19};
        Map<Integer, Integer> descriptors = new LinkedHashMap<>();
        for (int kind : kinds) {
            int at = world.address(1000 + 8 * descriptors.size());
            world.runtime.write(at, ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(kind).putInt(0).putInt(0).putInt(0).array());
            descriptors.put(kind, at);
        }
        int[] scalars = {0, 1, 2, 12, 19, 13, 14, 15, 16};
        ByteBuffer primitives = ByteBuffer.allocate(4 * scalars.length).order(ByteOrder.LITTLE_ENDIAN);
        for (int kind : scalars) {
            primitives.putInt(descriptors.get(kind));
        }
        int held = world.placed(primitives.array());
        world.runtime.runWith(RuntimeAbi.RUNTIME_INIT, world.runtime.call(RuntimeAbi.ALLOC_MARK), held);

        // Every tag there is and some there are not, with the second word naught or a descriptor of
        // each kind: a cell made as a unit or a shape, as another's descriptor, or as a scalar.
        // The second word naught, or a descriptor of each kind, by the kind it is of; and the table
        // of each leaf, which is the same whatever cell asks it.
        Map<Integer, Integer> seconds = new LinkedHashMap<>(Map.of(0, -1));
        descriptors.forEach((kind, at) -> seconds.put(at, kind));
        Map<Integer, Integer> tables = new LinkedHashMap<>();
        descriptors.forEach((kind, at) -> tables.put(at, world.table(Map.of(at, 5))));
        List<String> wrong = new ArrayList<>();
        for (int tag = 0; tag <= 21; tag++) {
            for (Map.Entry<Integer, Integer> second : seconds.entrySet()) {
                int cell = world.placed(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(tag).putInt(second.getKey()).putInt(0).putInt(0).array());
                int secondKind = second.getValue();
                // What a cell of each tag is made as: a unit by a unit's descriptor, a record by a
                // shape's or a newtype's, and a scalar by nothing but its tag.
                boolean wellFormed = switch (tag) {
                    case 0 -> secondKind == 3;
                    case 4 -> secondKind == 4 || secondKind == 17;
                    default -> true;
                };
                for (Map.Entry<Integer, Integer> leaf : descriptors.entrySet()) {
                    boolean is = world.runtime.call(RuntimeAbi.IS, cell, leaf.getValue()) != 0;
                    int classified = world.runtime.call(RuntimeAbi.CLASSIFY, cell, tables.get(leaf.getValue()));
                    if (classified != (is && wellFormed ? 5 : -1)) {
                        wrong.add("tag " + tag + ", second word " + second.getKey() + ", leaf of kind "
                                + leaf.getKey() + ": " + classified);
                    }
                }
            }
        }
        assertThat(wrong).isEmpty();
    }

    @Test
    void aCellMadeAsNothingIsNoLeaf() {
        World world = new World();
        int shape = world.address(10);
        int scalar = world.address(20);
        world.runtime.write(scalar, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0).array());
        int table = world.table(Map.of(world.address(5), 0, shape, 1, scalar, 2));

        // Held no descriptor, or the descriptor of a scalar: not made as that.
        assertThat(world.classified(0, table)).isEqualTo(-1);
        assertThat(world.classified(scalar, table)).isEqualTo(-1);
        assertThat(world.classified(shape, table)).isEqualTo(1);
    }

    @Test
    void aLookupInATableWithNoEmptySlotEnds() {
        World world = new World();
        // A table the compiler would not write: every slot holds a key, and the key asked for is not
        // one of them. A reader that looks until it finds an empty slot looks for ever.
        int[] keys = {world.address(1), world.address(2), world.address(3), world.address(4)};
        ByteBuffer full = ByteBuffer.allocate(4 + 8 * 4).order(ByteOrder.LITTLE_ENDIAN).putInt(3);
        for (int key : keys) {
            full.putInt(key).putInt(9);
        }
        int table = world.placed(full.array());

        assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> assertThat(world.classified(world.address(99), table)).isEqualTo(-1));
        assertThat(world.classified(keys[2], table)).isEqualTo(9);
    }

    @Test
    void aTableNobodyWroteEndsTheCallAsAnInvariantBroken() {
        World world = new World();

        assertThatThrownBy(() -> world.classified(world.address(5), 0)).isInstanceOf(ChicoryException.class);
        assertThat(world.runtime.failureRecord().cause())
                .contains(new FailureCause.Wasm(WasmFault.BACKEND_INVARIANT_BROKEN));
    }

    @Test
    void aTypeNothingAskedTheCasesOfEndsTheCallAsAnInvariantBroken() {
        World world = new World();
        // A set of alternatives whose bytes before it say no index of its cases was asked.
        int bare = world.address(2000);
        world.runtime.write(bare, ByteBuffer.allocate(24 + 8).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0).putInt(0).putInt(0).putInt(0).putInt(0).putInt(0)
                .putInt(5).putInt(0).array());
        int descriptor = bare + 24;

        assertThatThrownBy(() -> world.runtime.call(RuntimeAbi.CASE_OF,
                world.runtime.call(RuntimeAbi.UNIT, world.address(5)), descriptor))
                .isInstanceOf(ChicoryException.class);
        assertThat(world.runtime.failureRecord().cause())
                .contains(new FailureCause.Wasm(WasmFault.BACKEND_INVARIANT_BROKEN));
    }
}
