package souther.wasm.abi;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import souther.wasm.Running;

/**
 * The tree a set or a map changed one member at a time is held as stays a tree of the kind
 * {@code runtime/src/tree.rs} says it is, read node by node out of the runtime's memory.
 *
 * <p>What a set holds can be right while its tree is not: a rotation that keeps the order and gets a
 * size wrong, or a removal that leaves one side more than three times the other, answers every
 * question correctly and is only slower — until a later change reads the wrong size and puts a
 * member in the wrong place. So this does not ask the set what it holds. It reads the tree and holds
 * every node to the three things the tree is: its members in ascending order, its size the sizes
 * of its sides and one, and neither side more than three times the other where the two hold more
 * than one between them; and to holding what was put in. After every change of a long run of them,
 * in an order no tree grows balanced from, putting in and then taking out; and the tree a set was
 * before the run is still the tree it was after it.
 *
 * <p>A node is written once, when a change makes it, and never after: a change makes new nodes
 * along its path and shares the rest with the tree it was made from. So a node can break the rules
 * only when it is made, and after each change only the nodes new to the tree are read and held to
 * them; a node already held is not read again. At the end of each run the whole tree is held afresh,
 * which is also what says a shared node was not written over.
 */
class ATreeStaysOrderedAndBalancedTest {

    private static final int DELTA = 3;
    private static final int KIND_INT = 0;
    private static final int KIND_SET = 8;
    private static final int KIND_MAP = 9;
    /** Where a set's or a map's cell says which tree it is held as. */
    private static final int TREE = 16;
    /** How many bytes a node is: key, value, the side before, the side after, size. */
    private static final int NODE = 20;

    private final Running runtime = Running.runtimeWithSlots(RuntimeAbi.Operations.ORDER_INT);
    /** What each {@code Int} cell this made holds, so that a key is told without asking the runtime. */
    private final Map<Integer, Long> ints = new HashMap<>();
    /** The nodes already held to the rules, and what each subtree is. */
    private final Map<Integer, Subtree> held = new HashMap<>();

    /** How many a subtree holds, and its first and last key. */
    private record Subtree(int size, long first, long last) {
    }

    @Test
    void keepsASetsTreeOrderedSizedAndBalancedThroughEveryChange() {
        int ints = descriptor(KIND_INT);
        int sets = descriptor(KIND_SET, ints);
        int set = made(RuntimeAbi.Kernels.SET_EMPTY, sets);
        Map<Long, Long> members = new TreeMap<>();

        for (int x : scrambled(400, 7919)) {
            set = made(RuntimeAbi.Kernels.SET_INSERT, integer(x), set, sets);
            members.put((long) x, null);
            check(tree(set), members, false, "after putting in " + x);
        }
        int before = set;
        Map<Long, Long> all = new TreeMap<>(members);
        checkAfresh(tree(before), all, false, "after putting in all");

        for (int x : scrambled(400, 104729)) {
            if (x % 3 == 0) {
                continue;
            }
            set = made(RuntimeAbi.Kernels.SET_REMOVE, integer(x), set, sets);
            members.remove((long) x);
            check(tree(set), members, false, "after taking out " + x);
        }
        checkAfresh(tree(set), members, false, "after taking out all");

        // What every change since was made from is still what it was.
        checkAfresh(tree(before), all, false, "the tree before the removals");
    }

    @Test
    void keepsAMapsTreeOrderedSizedAndBalancedThroughEveryChange() {
        int ints = descriptor(KIND_INT);
        int maps = descriptor(KIND_MAP, ints, ints);
        int map = made(RuntimeAbi.Kernels.MAP_EMPTY, maps);
        Map<Long, Long> entries = new TreeMap<>();

        for (int x : scrambled(300, 7919)) {
            map = made(RuntimeAbi.Kernels.MAP_INSERT, integer(x), integer(10L * x), map, maps);
            entries.put((long) x, 10L * x);
        }
        checkAfresh(tree(map), entries, true, "after putting in all");
        // A key put in again stands over its new value, and the tree keeps its shape.
        for (int x : scrambled(300, 104729)) {
            if (x % 2 == 0) {
                map = made(RuntimeAbi.Kernels.MAP_INSERT, integer(x), integer(-x), map, maps);
                entries.put((long) x, (long) -x);
            } else if (x % 5 == 0) {
                map = made(RuntimeAbi.Kernels.MAP_REMOVE, integer(x), map, maps);
                entries.remove((long) x);
            }
            check(tree(map), entries, true, "after changing " + x);
        }
        checkAfresh(tree(map), entries, true, "after changing all");
    }

    /** The whole tree held to the rules, none of its nodes taken as held already. */
    private void checkAfresh(int tree, Map<Long, Long> members, boolean valued, String when) {
        held.clear();
        check(tree, members, valued, when);
    }

    /**
     * The tree's nodes not held yet held to the rules and to {@code members} — each key one of
     * them, and where {@code valued} standing over its value — and the tree holding as many.
     */
    private void check(int tree, Map<Long, Long> members, boolean valued, String when) {
        List<String> broken = new ArrayList<>();
        Subtree whole = subtree(tree, members, valued, broken);
        int size = whole == null ? 0 : whole.size();
        if (size != members.size()) {
            broken.add("holds " + size + " where " + members.size() + " were put in");
        }
        assertThat(broken).describedAs(when).isEmpty();
    }

    /** What a subtree is, each node of it not held yet read once and held to the rules. */
    private Subtree subtree(int node, Map<Long, Long> members, boolean valued, List<String> broken) {
        if (node == 0) {
            return null;
        }
        Subtree known = held.get(node);
        if (known != null) {
            return known;
        }
        ByteBuffer words = ByteBuffer.wrap(runtime.read(node, NODE)).order(ByteOrder.LITTLE_ENDIAN);
        long key = intOf(words.getInt(0));
        Subtree before = subtree(words.getInt(8), members, valued, broken);
        Subtree after = subtree(words.getInt(12), members, valued, broken);
        int b = before == null ? 0 : before.size();
        int a = after == null ? 0 : after.size();
        if (before != null && before.last() >= key || after != null && after.first() <= key) {
            broken.add("the node of " + key + " is not in ascending order with its sides");
        }
        if (words.getInt(16) != b + a + 1) {
            broken.add("the node of " + key + " says it holds " + words.getInt(16) + ", not " + (b + a + 1));
        }
        if (b + a > 1 && (a > DELTA * b || b > DELTA * a)) {
            broken.add("the node of " + key + " has sides of " + b + " and " + a);
        }
        if (!members.containsKey(key) || valued && intOf(words.getInt(4)) != members.get(key)) {
            broken.add("the node of " + key + " holds what was not put in");
        }
        Subtree made = new Subtree(b + a + 1,
                before == null ? key : before.first(), after == null ? key : after.last());
        held.put(node, made);
        return made;
    }

    private int tree(int collection) {
        return word(collection + TREE);
    }

    /**
     * A descriptor of that kind over those members, written into the runtime's memory: an
     * {@code Int}'s naming what orders two of them, which is what a set of them and a map keyed by
     * them ask, and the rest naming nothing.
     */
    private int descriptor(int kind, int... members) {
        ByteBuffer words = ByteBuffer.allocate(16 + 8 + 12 * members.length).order(ByteOrder.LITTLE_ENDIAN);
        words.putInt(0).putInt(0)
                .putInt(kind == KIND_INT ? runtime.slotOf(RuntimeAbi.Operations.ORDER_INT) : 0)
                .putInt(0);
        words.putInt(kind).putInt(members.length);
        for (int member : members) {
            words.putInt(0).putInt(0).putInt(member);
        }
        int at = runtime.call(RuntimeAbi.ALLOC, words.capacity());
        runtime.write(at, words.array());
        return at + 16;
    }

    /** What a kernel answers, a cell, for the cells and descriptors it was handed. */
    private int made(String kernel, long... arguments) {
        return (int) runtime.callWith(kernel, arguments)[0];
    }

    private int integer(long value) {
        int cell = (int) runtime.callWith(RuntimeAbi.INT, value)[0];
        ints.put(cell, value);
        return cell;
    }

    private long intOf(int cell) {
        Long value = ints.get(cell);
        return value != null ? value : runtime.callWith(RuntimeAbi.INT_VALUE, cell)[0];
    }

    private int word(int address) {
        return ByteBuffer.wrap(runtime.read(address, 4)).order(ByteOrder.LITTLE_ENDIAN).getInt();
    }

    private static List<Integer> scrambled(int n, long by) {
        return IntStream.range(0, n).map(i -> (int) ((i * by) % n)).boxed().toList();
    }
}
