package souther.wasm.link;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * What a program offers a caller and what it has to be given, which a component is built from and
 * its interfaces are written out from.
 *
 * <p>One value for both, because a component and the text of its interfaces are two accounts of
 * one offering, and two lists handed to each separately are two chances for the accounts to differ.
 *
 * @param behaviors every behavior's core export name, by the module that declares it, in the order
 *     the program declares them
 * @param readable every type a caller may read a value of on its own, by the module that declares
 *     it, in the order the program declares them: its name, and what
 *     {@link Component.Lifted#reading} names its function by
 * @param reaches the behaviors the program reaches out for, in the order it numbers them
 */
public record Offering(Map<String, Map<String, String>> behaviors,
        Map<String, Map<String, String>> readable, List<Component.Reach> reaches) {

    /**
     * Copies what it is given in the order it was given, which is the order things are offered, and
     * refuses what its interfaces could not be written as: two modules whose interfaces in one
     * package would have one name, which a component cannot export or import two interfaces under
     * and its text could not tell apart, and a module whose functions an interface could not name
     * ({@link Component#namesIn}).
     *
     * <p>So an offering there is is one a component and its text can both be written of, and
     * neither of them is where a program is found out to be refused. A core module is written
     * without one, and a program is not refused for a name it would have had in an interface it
     * is not written as.
     *
     * <p>Two things the program declares apart and an interface would name alike are the
     * program's to answer for. One thing handed twice — a behavior reached out for twice, which
     * would be given two numbers to be called by — is not, and is refused as what made this was
     * handed wrong ({@link InterfaceNames}).
     *
     * @throws ProgramRefused where the program offers or asks for what an interface cannot name
     * @throws IllegalArgumentException where one behavior is handed twice
     */
    public Offering {
        behaviors = inOrder(behaviors);
        readable = inOrder(readable);
        reaches = List.copyOf(reaches);
        apart(behaviors.keySet(), Component::offeredAs);
        apart(readable.keySet(), Component::readAs);
        Collection<String> asking = new LinkedHashSet<>();
        reaches.forEach(reach -> asking.add(reach.module()));
        apart(asking, Component::askedUnder);
        behaviors.forEach((module, named) -> Component.namesIn(module, named.keySet(), true));
        readable.forEach((module, named) -> Component.namesIn(module, named.keySet(), true));
        for (String module : asking) {
            Component.namesIn(module, Component.reachedIn(reaches, module), false);
        }
    }

    /**
     * Refuses two modules whose interfaces in one package would have one name: a component cannot
     * export or import two interfaces under it, and its text could not tell them apart. Asked of
     * the JSON interfaces and of the typed ones alike.
     *
     * @throws ProgramRefused where two of the program's modules come to one interface name
     */
    static void apart(Collection<String> modules, UnaryOperator<String> named) {
        InterfaceNames interfaces = new InterfaceNames("one package");
        for (String module : modules) {
            interfaces.give(named.apply(module), module, "the module " + module);
        }
    }

    /** What a program offers when it reads no type on its own and reaches out for nothing. */
    public static Offering ofBehaviors(Map<String, Map<String, String>> behaviors) {
        return new Offering(behaviors, Map.of(), List.of());
    }

    private static Map<String, Map<String, String>> inOrder(
            Map<String, Map<String, String>> byModule) {
        Map<String, Map<String, String>> held = new LinkedHashMap<>();
        byModule.forEach((module, named) ->
                held.put(module, Collections.unmodifiableMap(new LinkedHashMap<>(named))));
        return Collections.unmodifiableMap(held);
    }
}
