package souther.wasm.bench;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import souther.wasm.Compiled;
import souther.wasm.Running;
import souther.wasm.abi.RuntimeAbi;
import souther.wasm.lower.LeafTelling;

/**
 * What holding a behavior's answer to what it ensures costs a call, by how many rules it declares
 * and how many leaves the case each is guarded by covers.
 *
 * <p>Each export call folds over {@value #CALLS} values and calls the held behavior once for each,
 * from a body, so what is measured is the entry and its rules and not the crossing. Run by
 * {@code scripts/ensures-cost.sh} as {@link LeafPositionBench} is run, one JVM a cell, printing the
 * CPU time of its thread a call over the calls it counted.
 *
 * <pre>
 * EnsuresBench always rules 0 seconds [telling]      rules guarded by nothing, over an Int
 * EnsuresBench case rules leaves seconds [telling]   rules guarded by a sum of half the leaves
 * </pre>
 *
 * <p>{@code telling} is a {@link LeafTelling}, {@code BY_COST} where it is not given: run with
 * {@code COMPARING} and with {@code LOOKING_UP} at one size, the two say where comparing with each
 * leaf stops costing less than one lookup of it.
 *
 * <p>Zero rules is the same behavior declaring none, which this backend writes without an entry.
 */
public final class EnsuresBench {

    private static final int CALLS = 200;

    private EnsuresBench() {
    }

    public static void main(String[] arguments) {
        String work = arguments[0];
        int rules = Integer.parseInt(arguments[1]);
        int leaves = Integer.parseInt(arguments[2]);
        long seconds = Long.parseLong(arguments[3]);
        LeafTelling telling = arguments.length > 4 ? LeafTelling.valueOf(arguments[4])
                : LeafTelling.BY_COST;

        String source = switch (work) {
            case "always" -> "module bench\n\n"
                    + "behavior same : (x: Int, n: Int) -> Int\n"
                    + clauses(rules, "value >= n")
                    + "\nlet same (x, n) = x\n\n"
                    + "behavior total : (n: Int) -> Int\n\n"
                    + "let total (n) = List.fold((acc, x) -> same(x, n), 0, ["
                    + String.join(", ", Collections.nCopies(CALLS, "1")) + "])\n";
            case "case" -> {
                int half = leaves / 2;
                String declared = IntStream.range(0, leaves).mapToObj(i -> "data L" + i)
                        .collect(Collectors.joining("\n"));
                String first = IntStream.range(0, half).mapToObj(i -> "L" + i)
                        .collect(Collectors.joining(" | "));
                String second = IntStream.range(half, leaves).mapToObj(i -> "L" + i)
                        .collect(Collectors.joining(" | "));
                // The value is the last leaf of the first half: told by comparing, it is the
                // farthest from the start of the case its rules are guarded by.
                String value = "L" + (half - 1);
                yield "module bench\n\n" + declared + "\n\ndata A = " + first + "\ndata B = " + second
                        + "\ndata W = A | B\n\n"
                        + "behavior same : (x: W, n: Int) -> W\n"
                        + clauses(rules, "A -> n >= 0")
                        + "\nlet same (x, n) = x\n\n"
                        + "behavior total : (n: Int) -> W\n\n"
                        + "let total (n) = List.fold((acc, x) -> same(x, n), " + value + ", ["
                        + String.join(", ", Collections.nCopies(CALLS, value)) + "])\n";
            }
            default -> throw new IllegalArgumentException(work);
        };

        Running module = Running.linked(Compiled.module(Compiled.program(List.of(source)), telling));
        String input = "[1]";
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < 100; i++) {
            call(module, input, bytes);
        }
        // The CPU time of this thread over the calls counted and nothing else: compiling and the
        // calls that warm the interpreter up are before it.
        java.lang.management.ThreadMXBean threads =
                java.lang.management.ManagementFactory.getThreadMXBean();
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        long began = threads.getCurrentThreadCpuTime();
        int calls = 0;
        while (System.nanoTime() < end) {
            call(module, input, bytes);
            calls++;
        }
        long spent = threads.getCurrentThreadCpuTime() - began;
        System.out.printf("CPU_MS_PER_CALL %.4f%n", spent / 1e6 / calls);
    }

    /** {@code rules} clauses, each stating {@code rule}: the same one, so that a rule more is
     *  the same work more. */
    private static String clauses(int rules, String rule) {
        return IntStream.range(0, rules)
                .mapToObj(i -> "    ensures r" + i + " = " + rule + "\n")
                .collect(Collectors.joining());
    }

    private static void call(Running module, String input, byte[] bytes) {
        int mark = module.call(RuntimeAbi.ALLOC_MARK);
        int at = module.staged(input);
        module.callWithString("bench.total", at, bytes.length);
        module.call(RuntimeAbi.ALLOC_RESET, mark);
    }
}
