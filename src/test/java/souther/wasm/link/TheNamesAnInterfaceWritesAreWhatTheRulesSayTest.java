package souther.wasm.link;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The names an interface writes, held to the rules for them written out over every small case
 * and with no index: modules and declarations whose names are alike in what WIT keeps of a name
 * and in nothing else, every two and three of them, in every order.
 *
 * <p>What is held: a name is one WIT writes; two things are one name only where the rule says
 * they are refused; a declared type, a behavior's answer and a type of another interface are
 * never one name; and whether a scope refuses does not turn on the order it was handed things in.
 */
class TheNamesAnInterfaceWritesAreWhatTheRulesSayTest {

    /** Alike once the dot, the underscore and the capital are each a dash, and not otherwise. */
    private static final List<String> MODULES =
            List.of("a", "a.b", "a_b", "aB", "ab", "m1", "sales", "sales.order", "salesOrder");

    /**
     * Alike in the same way, and some that read as what the boundary itself makes: a name that
     * begins as a kind of name does ({@code TOrder}, {@code bCharge}), so that a module's last
     * word and a kind's mark could be taken for each other, and whole made names.
     */
    private static final List<String> DECLARED = List.of("Order", "order", "OrderLine",
            "order_line", "Line", "ChargeResult", "charge", "bCharge", "M1SalesTOrder", "TOrder",
            "Refusal", "Call", "Decode");

    private static boolean refuses(Runnable asked) {
        try {
            asked.run();
            return false;
        } catch (ProgramRefused _) {
            return true;
        }
    }

    /** Every list of two and of three of {@code from}, each thing at most once, in every order. */
    private static <T> List<List<T>> twoAndThreeOf(List<T> from) {
        List<List<T>> lists = new ArrayList<>();
        for (T first : from) {
            for (T second : from) {
                if (first.equals(second)) {
                    continue;
                }
                lists.add(List.of(first, second));
                for (T third : from) {
                    if (!third.equals(first) && !third.equals(second)) {
                        lists.add(List.of(first, second, third));
                    }
                }
            }
        }
        return lists;
    }

    /** The rule of a scope: refused where two things in it would be written as one name. */
    private static <T> boolean twoAreOneName(List<T> things, Map<T, String> writtenAs) {
        for (T one : things) {
            for (T other : things) {
                if (!one.equals(other) && writtenAs.get(one).equals(writtenAs.get(other))) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    void modulesAreRefusedWhereTwoWouldBeOnePackageInAnyOrder() {
        Map<String, String> writtenAs = new HashMap<>();
        MODULES.forEach(module -> writtenAs.put(module, Component.writable(module)));
        writtenAs.values().forEach(name -> assertTrue(InterfaceNames.writable(name), name));

        for (List<String> modules : twoAndThreeOf(MODULES)) {
            assertEquals(twoAreOneName(modules, writtenAs),
                    refuses(() -> Offering.apart(modules, Component::writable)),
                    () -> String.valueOf(modules));
        }
    }

    @Test
    void declarationsOfAModuleAreRefusedWhereTwoWouldBeOneInterfaceInAnyOrder() {
        Map<String, String> writtenAs = new HashMap<>();
        DECLARED.forEach(each -> writtenAs.put(each, Component.interfaceName(each)));
        writtenAs.values().forEach(name -> assertTrue(InterfaceNames.writable(name), name));

        for (List<String> declared : twoAndThreeOf(DECLARED)) {
            assertEquals(twoAreOneName(declared, writtenAs),
                    refuses(() -> Component.apartIn("typed-program", "shop", declared)),
                    () -> String.valueOf(declared));
        }
    }

    /**
     * Where the module ends and the declaration begins is kept, so {@code sales.order} with
     * {@code line} is not {@code sales} with {@code orderLine}: two interfaces are one name only
     * where their packages are and their own names are.
     */
    @Test
    void anInterfaceIsOneNameOnlyWhereItsModuleAndItsDeclarationBothAre() {
        record Declared(String module, String name) {}
        Map<String, Declared> named = new HashMap<>();
        for (String module : MODULES) {
            for (String declared : DECLARED) {
                String name = TypedOffering.interfaceOf(TypedOffering.PROGRAM, module, declared);
                Declared before = named.put(name, new Declared(module, declared));
                if (before != null) {
                    assertEquals(Component.writable(before.module()), Component.writable(module),
                            name);
                    assertEquals(Component.interfaceName(before.name()),
                            Component.interfaceName(declared), name);
                }
            }
        }
    }

    /**
     * What a types interface declares and what it uses of another's: a type the model declares,
     * the answer of a behavior, and each of those as another module's interface has it. No two
     * of them are one name but the same kind of thing of the same written name, in modules that
     * are one package, which is what is refused where the modules are.
     */
    @Test
    void aDeclaredTypeAnAnswerAndATypeOfAnothersAreNeverOneName() {
        record Made(String kind, String module, String written) {}
        Map<String, Made> named = new HashMap<>();
        List<Made> made = new ArrayList<>();
        for (String declared : DECLARED) {
            String written = Component.interfaceName(declared);
            made.add(new Made("declared", "", written));
            made.add(new Made("answer", "", written));
            for (String module : MODULES) {
                made.add(new Made("declared", Component.writable(module), written));
                made.add(new Made("answer", Component.writable(module), written));
            }
        }
        for (Made each : made) {
            String inItsOwn = each.kind().equals("declared")
                    ? TypedOffering.declared(each.written())
                    : TypedOffering.answerOf(each.written());
            String name = each.module().isEmpty() ? inItsOwn
                    : TypedOffering.usedAs(new WitType.Named(moduleWritten(each.module()),
                            inItsOwn));
            assertTrue(InterfaceNames.writable(name), name);
            Made before = named.put(name, each);
            assertTrue(before == null || before.equals(each), () -> before + " and " + each
                    + " are both " + name);
        }
    }

    /** A module of {@link #MODULES} that is written as {@code written}. */
    private static String moduleWritten(String written) {
        return MODULES.stream().filter(module -> Component.writable(module).equals(written))
                .findFirst().orElseThrow();
    }
}
