package souther.wasm;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.StringJoiner;

/**
 * Why something failed, as the command says it: the one place a throwable becomes words.
 *
 * <p>What this project's code throws carries a sentence, written where it was thrown by whoever
 * knew what was being done, and is said as that sentence. What anything else throws does not: the
 * message of a file that is not there is its path and nothing more, and of a source that is not
 * UTF-8 it is {@code Input length = 1}. What it was is in the name of its class and in what caused
 * it, so one of those is said as what it is and everything that caused it.
 *
 * <p>Whose a throwable is, is who threw it and not its type, so it is read off where it was thrown
 * from, and off the type only where it carries no trace.
 */
final class Said {

    private static final String OURS = "souther.";

    private Said() {
    }

    /** Why, for {@code thrown}. */
    static String why(Throwable thrown) {
        return (ours(thrown) && thrown.getMessage() != null)
                ? thrown.getMessage()
                : whole(thrown);
    }

    /**
     * What {@code thrown} is and what each thing that caused it is, each said once: a cause is
     * whatever someone's code set it to, and saying why has to end.
     */
    private static String whole(Throwable thrown) {
        Set<Throwable> said = Collections.newSetFromMap(new IdentityHashMap<>());
        StringJoiner line = new StringJoiner(": ");
        for (Throwable each = thrown; each != null; each = each.getCause()) {
            if (!said.add(each)) {
                line.add("caused by what is already said");
                break;
            }
            line.add(each.toString());
        }
        return line.toString();
    }

    private static boolean ours(Throwable thrown) {
        StackTraceElement[] trace = thrown.getStackTrace();
        return trace.length == 0
                ? thrown.getClass().getName().startsWith(OURS)
                : trace[0].getClassName().startsWith(OURS);
    }
}
