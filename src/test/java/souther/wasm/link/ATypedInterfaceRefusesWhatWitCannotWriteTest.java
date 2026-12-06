package souther.wasm.link;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import souther.wasm.Compiled;
import souther.wasm.lower.WasmCompiler;

/**
 * What a typed interface could not write, refused when the offering is made rather than found out
 * by the reader handed the text: a type that holds itself, and one name given to two things in one
 * interface.
 */
class ATypedInterfaceRefusesWhatWitCannotWriteTest {

    @Test
    void refusesATypeThatHoldsItselfWhereItCrosses() {
        var program = Compiled.program(List.of("""
                module trees exposing ( Tree, size )

                data Tree = { label: String, children: List<Tree> }

                behavior size : (tree: Tree) -> Int

                let size (tree) = List.length(tree.children)
                """));

        assertThatThrownBy(() -> WasmCompiler.typedOffering(program))
                .isInstanceOf(ProgramRefused.class)
                .hasMessageContaining("trees.tree -> trees.tree")
                .hasMessageContaining("no recursive type");
    }

    @Test
    void writesAProgramWhoseTypeHoldsItselfWhereNothingCrossesWithIt() {
        var program = Compiled.program(List.of("""
                module trees exposing ( count )

                data Tree = { label: String, children: List<Tree> }

                behavior count : (n: Int) -> Int

                let count (n) = List.length([Tree { label = "a", children = [] }]) + n
                """));

        assertThat(TypedWitText.of(WasmCompiler.typedOffering(program)))
                .contains("%call: func(%n: s64) -> result<s64, %refusal>;")
                .doesNotContain("record %tree ");
    }

    /**
     * A behavior has an interface of its own, where its function is called what every behavior's
     * is and a type it uses is called by the type's module and name: so a behavior called what a
     * type is, is written.
     */
    @Test
    void writesABehaviorNamedAsATypeItsInterfaceUses() {
        var program = Compiled.program(List.of("""
                module shapes exposing ( LineItem, line_item )

                data LineItem = { x: Int }

                behavior line_item : (x: Int) -> LineItem

                let line_item (x) = LineItem { x = x }
                """));

        assertThat(TypedWitText.of(WasmCompiler.typedOffering(program)))
                .contains("export souther:typed-program-shapes/%line-item@", """
                          interface %line-item {
                            use souther:typed-types/%shapes@
                        """.strip(), ".{%line-item as %m1-shapes-line-item};",
                        "%call: func(%x: s64) -> result<%m1-shapes-line-item, %refusal>;");
    }

    @Test
    void refusesTwoTypesTheTypedInterfaceWouldCallByOneName() {
        var program = Compiled.program(List.of("""
                module demo exposing ( SkuCode, Sku_code, both )

                data SkuCode = String

                data Sku_code = String

                behavior both : (a: SkuCode, b: Sku_code) -> Int

                let both (a, b) = 1
                """));

        assertThatThrownBy(() -> WasmCompiler.typedOffering(program))
                .isInstanceOf(ProgramRefused.class)
                .hasMessageContaining("demo.SkuCode")
                .hasMessageContaining("demo.Sku_code")
                .hasMessageContaining("sku-code");
    }

    /**
     * Two things Souther tells apart that one scope of a typed interface would give one name, in
     * every scope whose names are made from what Souther wrote: a record's fields, a function's
     * parameters, a union's cases, and a module's types interface, where a type and the answer of
     * a behavior nobody named meet whichever of the two takes the name first.
     */
    @Test
    void refusesTwoThingsSoutherTellsApartInEveryScopeTheirNamesAreMadeIn() {
        Map<String, String> programs = new LinkedHashMap<>();
        programs.put("the record demo.Line", """
                module demo exposing ( Line, total )

                data Line = { withVat: Int, with_vat: Int }

                behavior total : (line: Line) -> Int

                let total (line) = line.withVat
                """);
        programs.put("the parameters of demo.priced", """
                module demo exposing ( priced )

                behavior priced : (withVat: Int, with_vat: Int) -> Int

                let priced (withVat, with_vat) = withVat
                """);
        programs.put("the cases of demo.Code", """
                module demo exposing ( Code, read )

                data SkuCode

                data Sku_code

                data Code = SkuCode | Sku_code

                behavior read : (code: Code) -> Int

                let read (code) = 1
                """);
        // The type takes foo-result before the answer is declared: it is what foo takes.
        programs.put("demo.Foo_result and the answer of demo.foo", """
                module demo exposing ( Foo_result, foo )

                data Red

                data Green

                data Foo_result = { n: Int }

                behavior foo : (given: Foo_result) -> Red | Green

                let foo (given) = if given.n > 0 then Red else Green
                """);
        // The answer takes foo-result before the type is declared: only a later behavior names it.
        programs.put("the answer of demo.foo and demo.Foo_result", """
                module demo exposing ( Foo_result, foo, bar )

                data Red

                data Green

                data Foo_result = { n: Int }

                behavior foo : (n: Int) -> Red | Green

                behavior bar : (given: Foo_result) -> Int

                let foo (n) = if n > 0 then Red else Green

                let bar (given) = given.n
                """);

        // Two behaviors whose answers come to one name, one offered and one only asked for: their
        // functions are in two interfaces and never meet, and their answers are in one.
        programs.put("the answer of demo.withVat and the answer of demo.with_vat", """
                module demo exposing ( withVat, priced )

                data Red

                data Green

                data Blue

                behavior withVat : (n: Int) -> Red | Green

                behavior with_vat : (n: Int) -> Green | Blue

                behavior priced : (n: Int) -> Int
                    depends on with_vat

                let withVat (n) = if n > 0 then Red else Green

                let priced (n, with_vat) = match with_vat(n) with
                    | Green -> 1
                    | Blue -> 2
                """);

        programs.forEach((said, source) ->
                assertThatThrownBy(() -> WasmCompiler.typedOffering(Compiled.program(List.of(source))))
                        .describedAs(said)
                        .isInstanceOf(ProgramRefused.class)
                        .hasMessageContaining(said));
    }

    /** A type called what the boundary calls one of its own is used under the type's own name. */
    @Test
    void writesATypeNamedAsWhatARefusedCallAnswers() {
        var program = Compiled.program(List.of("""
                module tracker exposing ( Issue, opened )

                data Issue = { title: String }

                behavior opened : (title: String) -> Issue

                let opened (title) = Issue { title = title }
                """));

        assertThat(TypedWitText.of(WasmCompiler.typedOffering(program)))
                .contains("%issue as %m1-tracker-issue", "record %issue { %path: string",
                        "%call: func(%title: string) -> result<%m1-tracker-issue, %refusal>;");
    }
}
