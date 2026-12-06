package souther.wasm.link;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import souther.wasm.Compiled;
import souther.wasm.lower.WasmCompiler;

/**
 * A behavior, and a type a caller reads on its own, each have an interface of their own: in a
 * package of their module, called what the model calls them, holding one function called what every
 * such interface calls its own. A type the interface uses is called there by the type's module and
 * name. So what the boundary calls its own ({@code call}, {@code decode}, {@code refusal}) is no
 * name a model can take, and whose an interface or a type is, is read off its name.
 */
class AFunctionHasAnInterfaceOfItsOwnThatNoNameOfTheModelsReachesTest {

    private static String witOf(String... sources) {
        return TypedWitText.of(WasmCompiler.typedOffering(Compiled.program(List.of(sources))));
    }

    /** Where a module's name ends and a behavior's begins is where the {@code /} is. */
    @Test
    void aModuleAndABehaviorAreToldApartHoweverTheirNamesRunTogether() {
        String wit = witOf("""
                module shop.order exposing ( admit )

                behavior admit : (n: Int) -> Int

                let admit (n) = n
                """, """
                module shop exposing ( orderAdmit )

                behavior orderAdmit : (n: Int) -> Int

                let orderAdmit (n) = n + 1
                """);

        assertThat(wit).contains(
                "export souther:typed-program-shop-order/%admit@" + TypedOffering.VERSION + ";",
                "export souther:typed-program-shop/%order-admit@" + TypedOffering.VERSION + ";");
    }

    /**
     * Two types of one name from two modules, and two whose module and name run together to the
     * same words, are each called by their own in the one interface that uses them all.
     */
    @Test
    void theTypesAnInterfaceUsesAreToldApartByTheirModules() {
        String wit = witOf("""
                module sales exposing ( Order, OrderLine )

                data Order = { n: Int }

                data OrderLine = { n: Int }
                """, """
                module sales.order exposing ( Line )

                data Line = { n: Int }
                """, """
                module shipping exposing ( Order, sent )

                import sales
                import sales.order

                data Order = { n: Int }

                behavior sent : (sold: sales.Order, line: sales.OrderLine, part: sales.order.Line,
                                 shipped: Order) -> Int

                let sent (sold, line, part, shipped) = sold.n + line.n + part.n + shipped.n
                """);

        assertThat(wit).contains("%call: func(%sold: %m1-sales-t-order, %line: %m1-sales-t-order-line, "
                + "%part: %m2-sales-order-t-line, %shipped: %m1-shipping-t-order) -> "
                + "result<s64, %refusal>;");
    }

    /** A module and a behavior called what WIT has a word for are written as names all the same. */
    @Test
    void aWordOfWitsIsWrittenAsAName() {
        String wit = witOf("""
                module record exposing ( Variant, func )

                data Variant = { n: Int }

                behavior func : (variant: Variant) -> Int

                let func (variant) = variant.n
                """);

        assertThat(wit).contains("import souther:typed-types/%record@",
                "export souther:typed-program-record/%func@", "  interface %func {",
                "use souther:typed-types/%record@" + TypedOffering.VERSION
                        + ".{%t-variant as %m1-record-t-variant};");
    }

    /** What the boundary calls its own is a model's to call its own things too. */
    @Test
    void aModelNamesItsOwnWhatTheBoundaryNamesItsOwn() {
        String wit = witOf("""
                module words exposing ( Call, Decode )

                data Call = { n: Int }

                data Decode = { n: Int }
                """, """
                module names exposing ( Refusal, Ended, Issue, InvalidAnswer, call, decode )

                import words ( Call, Decode )

                data Refusal = { n: Int }

                data Ended = { n: Int }

                data Issue = { n: Int }

                data InvalidAnswer = { n: Int }

                behavior call : (refusal: Refusal, ended: Ended, issue: Issue,
                                 answer: InvalidAnswer) -> Call

                let call (refusal, ended, issue, answer) = Call { n = refusal.n }

                behavior decode : (call: Call) -> Decode

                let decode (call) = Decode { n = call.n }
                """);

        assertThat(wit).contains(
                "export souther:typed-program-names/%call@", "export souther:typed-program-names/%decode@",
                "export souther:typed-decode-words/%call@", "export souther:typed-decode-words/%decode@",
                "%call: func(%refusal: %m1-names-t-refusal, %ended: %m1-names-t-ended, "
                        + "%issue: %m1-names-t-issue, %answer: %m1-names-t-invalid-answer) -> "
                        + "result<%m1-words-t-call, %refusal>;",
                "%decode: func(%value: %m1-names-t-refusal) -> "
                        + "result<%m1-names-t-refusal, %refusal>;");
    }

    /**
     * What is written for a behavior or a type is of it alone: each interface of a program is
     * written the same, to the letter, when the model declares more beside it.
     */
    @Test
    void whatIsWrittenForADeclarationDoesNotChangeWithWhatElseIsDeclared() {
        String alone = """
                module shop exposing ( Order, admit )

                data Order = { n: Int }

                behavior admit : (order: Order) -> Int

                let admit (order) = order.n
                """;
        String more = """
                module shop exposing ( Added, Order, addedOf, admit )

                data Added = { n: Int }

                behavior addedOf : (n: Int) -> Added

                let addedOf (n) = Added { n = n }

                data Order = { n: Int }

                behavior admit : (order: Order) -> Int

                let admit (order) = order.n
                """;

        assertThat(interfacesOf(witOf(more, """
                module other exposing ( Order, admit )

                data Order = { n: Int }

                behavior admit : (order: Order) -> Int

                let admit (order) = order.n
                """))).containsAll(interfacesOf(witOf(alone)));
    }

    /** Each interface of functions a WIT text holds, with the package it is in, as written. */
    private static List<String> interfacesOf(String wit) {
        List<String> interfaces = new ArrayList<>();
        String held = null;
        StringBuilder writing = null;
        for (String line : wit.lines().toList()) {
            if (line.startsWith("package souther:typed-") && !line.contains(TypedOffering.TYPES)) {
                held = line;
            } else if (line.startsWith("package ")) {
                held = null;
            } else if (held != null && line.startsWith("  interface ")) {
                writing = new StringBuilder(held).append('\n').append(line).append('\n');
            } else if (writing != null && line.equals("  }")) {
                interfaces.add(writing.toString());
                writing = null;
            } else if (writing != null) {
                writing.append(line).append('\n');
            }
        }
        return interfaces;
    }
}
