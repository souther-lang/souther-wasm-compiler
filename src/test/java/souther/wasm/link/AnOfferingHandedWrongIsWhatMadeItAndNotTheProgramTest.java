package souther.wasm.link;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * What an offering is handed wrong is what handed it, and is not said as a program refused.
 *
 * <p>An offering is made from what this backend read of a program, and the program is refused
 * only for what it asked for: two things it tells apart that an interface would name alike. One
 * thing handed twice, a name made already that WIT does not write, a name that names nothing, a
 * record of nothing — none of those is something a program written otherwise would not have
 * asked for, and each is refused as what made the offering. The checks are the ones that refuse a
 * program too, so each is asked here of the scope it is found in: the functions a component asks
 * for, a module's types interface, a record's fields, a variant's and an enum's cases, a
 * function's parameters, and what names a type.
 */
class AnOfferingHandedWrongIsWhatMadeItAndNotTheProgramTest {

    /** A behavior reached out for is numbered by where it stands, and two numbers for one is no
     *  program's: Souther declares a behavior once. Two that an interface would name alike are. */
    @Test
    void aBehaviorReachedOutForTwiceIsHandedWrongAndTwoNamedAlikeAreTheProgramRefused() {
        assertThatThrownBy(() -> new Offering(Map.of(), Map.of(), List.of(
                new Component.Reach("demo", "withVat"), new Component.Reach("demo", "withVat"))))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("demo.withVat twice");
        assertThatThrownBy(() -> new Offering(Map.of(), Map.of(), List.of(
                new Component.Reach("demo", "withVat"), new Component.Reach("demo", "with_vat"))))
                .isInstanceOf(ProgramRefused.class);
    }

    @Test
    void whatATypedOfferingIsHandedWrongIsWhatMadeIt() {
        WitType.Record line = new WitType.Record("t-line", List.of(
                new WitType.Field("amount", WitType.S64)));
        WitType.Field given = new WitType.Field("given", new WitType.Named("demo", "t-line"));
        assertThatCode(() -> typed(List.of(line), List.of(given)))
                .as("the offering each of these is one thing away from").doesNotThrowAnyException();

        Map<String, Supplier<TypedOffering>> handed = new LinkedHashMap<>();
        handed.put("the type t-line twice", () -> typed(List.of(line, line), List.of(given)));
        handed.put("the field amount twice", () -> typed(List.of(new WitType.Record("t-line",
                List.of(line.fields().get(0), line.fields().get(0)))), List.of(given)));
        handed.put("the case red twice", () -> typed(List.of(line,
                new WitType.Variant("t-signal", List.of(new WitType.Case("red", null),
                        new WitType.Case("red", null)))), List.of(given)));
        handed.put("the case red twice, of an enum", () -> typed(List.of(line,
                new WitType.Enumeration("t-colour", List.of("red", "red"))), List.of(given)));
        handed.put("starts as nothing it declares does", () -> typed(List.of(line,
                new WitType.Alias("m1-demo-t-line", WitType.S64)), List.of(given)));
        handed.put("the parameter given twice", () -> typed(List.of(line), List.of(given, given)));
        handed.put("which is not a name WIT writes", () -> typed(List.of(new WitType.Record(
                "t-line", List.of(new WitType.Field("Amount", WitType.S64)))), List.of(given)));
        handed.put("declares nothing under that name", () -> typed(List.of(line), List.of(
                new WitType.Field("given", new WitType.Named("demo", "t-missing")))));
        handed.put("a record of nothing", () -> typed(List.of(line,
                new WitType.Record("t-empty", List.of())), List.of(given)));

        handed.forEach((said, made) -> assertThatThrownBy(made::get)
                .describedAs(said)
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(said.replace(", of an enum", "")));
    }

    /** One module's types and one behavior of it, {@code demo.total}, taking {@code parameters}. */
    private static TypedOffering typed(List<WitType.Declaration> types,
            List<WitType.Field> parameters) {
        return new TypedOffering(Map.of("demo", types),
                Map.of("demo", Map.of("total",
                        new TypedOffering.Function(parameters, WitType.S64))),
                Map.of(), Map.of());
    }
}
