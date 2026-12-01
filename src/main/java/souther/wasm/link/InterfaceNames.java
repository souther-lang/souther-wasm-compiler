package souther.wasm.link;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The names one scope of an interface gives — a package's interfaces, an interface's functions and
 * types, a record's fields, a function's parameters — each to one thing, and the one rule for what
 * a name WIT writes is.
 *
 * <p>A name two different things come to is the program's to answer for: Souther told the two
 * apart, and the interface cannot. One thing handed a name twice is not: the program declared it
 * once, and what handed it here twice is what went wrong. Which it was is told by what the name is
 * given to, compared by {@code equals}, and not by which scope found it — the same scope sees both.
 * So a scope is handed what each name is for. Where what hands it the names holds nothing of the
 * program's but the names themselves — a record's fields, as WIT writes them — the name is all
 * there is to tell one thing from another, and a name handed twice is one thing handed twice: the
 * names were the program's to keep apart where they were made from what Souther wrote, and that is
 * where two that come to one are refused.
 *
 * <p>Whether a name is one WIT writes is asked apart from this ({@link #writable}), because whose
 * a name that is not is depends on who made it: made here from a name Souther wrote, it is the
 * program's ({@link #refusedUnlessWritable}); handed here already made, it is what made it.
 */
public final class InterfaceNames {

    private static final Pattern WRITABLE = Pattern.compile("[a-z][a-z0-9]*(-[a-z0-9]+)*");

    private final String where;
    private final Map<String, Object> givenTo = new HashMap<>();
    private final Map<String, String> said = new HashMap<>();

    /**
     * A scope with no name given yet.
     *
     * @param where the scope, as a failure says it
     */
    public InterfaceNames(String where) {
        this.where = where;
    }

    /** The scope, as a failure says it. */
    public String where() {
        return where;
    }

    /**
     * Gives {@code name} to {@code thing}.
     *
     * @param name the name, as WIT writes it
     * @param thing what it names, told from every other thing by {@code equals}
     * @param what what it names, as a failure says it
     * @throws ProgramRefused where another thing has the name already
     * @throws IllegalArgumentException where {@code thing} has been given it already
     */
    public void give(String name, Object thing, String what) {
        Object taken = givenTo.putIfAbsent(name, thing);
        if (taken == null) {
            said.put(name, what);
        } else if (taken.equals(thing)) {
            throw new IllegalArgumentException(where + " is handed " + what + " twice, as "
                    + name);
        } else {
            throw new ProgramRefused(where + " would give the name " + name + " to both "
                    + said.get(name) + " and " + what + ", and WIT gives a name one thing");
        }
    }

    /** Whether WIT writes {@code name} as a name: words of lower-case letters and digits, each but
     *  the first after a dash, the first beginning with a letter. */
    public static boolean writable(String name) {
        return WRITABLE.matcher(name).matches();
    }

    /**
     * {@code name}, which was made here from a name Souther wrote, or the program refused for it.
     *
     * @param name what Souther's name came to
     * @param what what Souther wrote, as the refusal says it
     * @throws ProgramRefused where WIT does not write it
     */
    public static String refusedUnlessWritable(String name, String what) {
        if (!writable(name)) {
            throw new ProgramRefused(what + " comes to " + name
                    + ", which is not a name an interface writes");
        }
        return name;
    }
}
