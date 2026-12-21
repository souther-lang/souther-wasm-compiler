package souther.wasm.link;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import souther.wasm.Compiled;
import souther.wasm.lower.WasmCompiler;

/**
 * A module's types interface holds the types the model declares beside names made for it: a type
 * of another module it uses, and the answer of a behavior nobody named. Each kind starts as no
 * other does, so a model that declares a type under the very words a made name comes to gets both,
 * and each is named where it is used as the one it is.
 */
class ATypesInterfaceTellsWhatItMakesFromWhatTheModelDeclaresTest {

    private static final String SALES = """
            module sales exposing ( Order )

            data Order = { amount: Int }
            """;

    @Test
    void aTypeCalledWhatAnothersTypeIsUsedAsIsDeclaredBesideIt() {
        String wit = witOf(SALES, """
                module shipping exposing ( Parcel, M1SalesOrder, M1SalesTOrder )

                import sales

                data M1SalesOrder = Int

                data M1SalesTOrder = Int

                data Parcel = { order: sales.Order, plain: M1SalesOrder, marked: M1SalesTOrder }
                """);

        assertThat(wit).contains(
                "use %sales.{%t-order as %m1-sales-t-order};",
                "type %t-m1-sales-order = s64;", "type %t-m1-sales-t-order = s64;",
                "record %t-parcel { %order: %m1-sales-t-order, %plain: %t-m1-sales-order, "
                        + "%marked: %t-m1-sales-t-order }");
    }

    @Test
    void aTypeCalledWhatABehaviorsAnswerIsIsDeclaredBesideIt() {
        String wit = witOf("""
                module shop exposing ( Charge_result, BChargeResult, charge )

                data Paid

                data Unpaid

                data Charge_result = { n: Int }

                data BChargeResult = { n: Int }

                behavior charge : (plain: Charge_result, marked: BChargeResult) -> Paid | Unpaid

                let charge (plain, marked) = if plain.n > marked.n then Paid else Unpaid
                """);

        assertThat(wit).contains(
                "record %t-charge-result { %n: s64 }", "record %t-b-charge-result { %n: s64 }",
                "enum %b-charge-result { %paid, %unpaid }",
                "%call: func(%plain: %m1-shop-t-charge-result, %marked: %m1-shop-t-b-charge-result)"
                        + " -> result<%m1-shop-b-charge-result, %refusal>;");
    }

    /**
     * What a types interface calls a type, an answer and a type it uses is each of the thing alone:
     * every one of a model's is called the same when the model declares more around it, in another
     * order.
     */
    @Test
    void whatADeclarationIsCalledDoesNotChangeWithWhatElseIsDeclared() {
        String alone = """
                module shop exposing ( Basket, charge )

                import sales

                data Paid

                data Unpaid

                data Basket = { order: sales.Order }

                behavior charge : (basket: Basket) -> Paid | Unpaid

                let charge (basket) = if basket.order.amount > 0 then Paid else Unpaid
                """;
        String more = """
                module shop exposing ( Basket, Refund, charge, giveBack )

                import sales

                data Refunded

                data Kept

                data Refund = { order: sales.Order, m1SalesOrder: Int }

                behavior giveBack : (given: Refund) -> Refunded | Kept

                let giveBack (given) = if given.m1SalesOrder > 0 then Refunded else Kept

                data Unpaid

                data Paid

                data Basket = { order: sales.Order }

                behavior charge : (basket: Basket) -> Paid | Unpaid

                let charge (basket) = if basket.order.amount > 0 then Paid else Unpaid
                """;

        assertThat(declaredIn(witOf(SALES, more), "shop"))
                .containsAll(declaredIn(witOf(SALES, alone), "shop"));
    }

    private static String witOf(String... sources) {
        return TypedWitText.of(WasmCompiler.typedOffering(Compiled.program(List.of(sources))));
    }

    /** Each line of one module's types interface, as written: what it uses and what it declares. */
    private static List<String> declaredIn(String wit, String module) {
        List<String> lines = wit.lines().toList();
        int from = lines.indexOf("  interface %" + module + " {");
        return lines.subList(from + 1, from + lines.subList(from, lines.size()).indexOf("  }"));
    }
}
