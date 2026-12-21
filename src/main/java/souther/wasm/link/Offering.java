package souther.wasm.link;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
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
     * refuses what its interfaces could not be written as: two modules whose packages would have
     * one name, and two behaviors or two types of a module whose interfaces would
     * ({@link Component#apartIn}).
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
        apart(behaviors.keySet(), Component::writable);
        apart(readable.keySet(), Component::writable);
        Map<String, List<String>> asking = new LinkedHashMap<>();
        reaches.forEach(reach -> asking.computeIfAbsent(reach.module(), held -> new ArrayList<>())
                .add(reach.behavior()));
        apart(asking.keySet(), Component::writable);
        behaviors.forEach((module, named) -> Component.offeredApart(module, named.keySet()));
        readable.forEach((module, named) -> Component.readApart(module, named.keySet()));
        asking.forEach(Component::askedApart);
    }

    /**
     * Refuses two modules whose packages would have one name: the interfaces of the one could
     * not be told from those of the other. Asked of the JSON interfaces and of the typed ones
     * alike.
     *
     * @throws ProgramRefused where two of the program's modules come to one interface name
     */
    static void apart(Collection<String> modules, UnaryOperator<String> named) {
        InterfaceNames interfaces = new InterfaceNames("the packages of one kind");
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
